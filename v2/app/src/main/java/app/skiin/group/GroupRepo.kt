package app.skiin.group

import android.content.Context
import app.skiin.Prefs
import app.skiin.avatar.MyAvatar
import app.skiin.net.Api
import app.skiin.net.ints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

data class Member(val id: String, val name: String, val avatar: List<Int>?, val hidden: Boolean)

data class GroupView(val id: String, val name: String, val admin: String, val members: List<Member>, val invite: String?) {
    companion object {
        fun of(j: JSONObject): GroupView {
            val ms = j.optJSONArray("members")
            return GroupView(
                j.getString("id"), j.optString("name"), j.optString("admin"),
                (0 until (ms?.length() ?: 0)).map { i ->
                    val m = ms!!.getJSONObject(i)
                    Member(m.getString("id"), m.optString("name").takeUnless { m.isNull("name") } ?: "", m.optJSONArray("avatar").ints(),
                        m.optBoolean("hidden"))
                },
                j.optJSONObject("invite")?.optString("code")?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** A friend's last point. [doing] is lift, ski, stand, walk, eat or unknown; never a speed. */
data class Point(val member: String, val lat: Double, val lon: Double, val alt: Double?, val t: Long, val doing: String, val site: String) {
    companion object {
        fun of(j: JSONObject) = Point(
            j.getString("member"), j.getDouble("lat"), j.getDouble("lon"),
            if (j.isNull("alt")) null else j.optDouble("alt"), j.getLong("t"), j.optString("doing", "unknown"), j.optString("site"),
        )
    }
}

data class Voice(val id: String, val from: String, val t: Long, val ms: Int)

/** What the group screens show. [loaded] is false until the server answered once or a saved copy was read. */
data class GroupUi(
    val loaded: Boolean = false,
    val me: String? = null,
    val myName: String = "",
    val group: GroupView? = null,
    val points: Map<String, Point> = emptyMap(),
    val offline: Boolean = false,
    val removedFrom: String? = null,
    val voice: Voice? = null,
    val speaker: String? = null,
    /** When the speaker's floor ends (server time); a new floor of the same speaker changes it. */
    val speakerUntil: Long = 0,
) {
    /**
     * This view with my display name set to [name]: the name the screens ask for before a group or a contribution,
     * and my own line in the list of members. An empty [name] changes nothing: a name is never taken away here.
     */
    fun named(name: String): GroupUi {
        if (name.isEmpty()) return this
        val mine = me
        val renamed = if (mine == null) group else group?.let { g -> g.copy(members = g.members.map { if (it.id == mine) it.copy(name = name) else it }) }
        return copy(myName = name, group = renamed)
    }

    companion object {
        /**
         * My name after an answer of the server. While a save of "הדמות שלי" still waits for the server ([waiting]),
         * the phone's own name ([phone]) is the later one and stays; else the server's, or the phone's when the
         * server has none. So a name saved on the phone is never asked for a second time, and an answer that is
         * older than the save does not bring the old name back.
         */
        fun nameAfter(server: String, phone: String, waiting: Boolean): String =
            if (waiting && phone.isNotEmpty()) phone else server.ifEmpty { phone }
    }
}

/**
 * The one holder of the group: the screens read [state], the recording reads [Prefs.groupId] and [Prefs.hideMe].
 * The last group view is kept on the phone, so the screen opens with it at once and without signal.
 */
object GroupRepo {
    private val flow = MutableStateFlow(GroupUi())
    val state: StateFlow<GroupUi> get() = flow

    /**
     * Goes up at every [reset] ("מחק הכול"). A call to the server that was on its way when the person was erased
     * comes back with the erased account's answer; whoever read [mark] before the call writes through [since],
     * which drops it.
     */
    @Volatile
    private var epoch = 0

    /** [reset] and every write of an answer take turns, so an answer is never written just after the erasing. */
    private val gate = Any()

    /**
     * "מחק הכול" (the account's wipe): my name, my account and the group held in memory are dropped, so the erased
     * person's name is not shown, not used to skip the name question and not handed to the next account. Answers
     * still on their way are dropped ([since]). The next [warm] reads the (emptied) storage anew. Safe on any
     * thread.
     */
    fun reset() = synchronized(gate) {
        epoch++
        flow.value = GroupUi()
    }

    /** Read before a call to the server whose answer is then written through [since]. */
    internal fun mark(): Int = epoch

    /** Runs [write] unless the person was erased ([reset]) since [at] was read with [mark]. */
    internal fun since(at: Int, write: () -> Unit) {
        synchronized(gate) { if (at == epoch) write() }
    }

    private fun keep(ctx: Context, g: GroupView?, raw: JSONObject?) {
        val p = Prefs(ctx)
        p.groupId = g?.id ?: ""
        p.groupCache = raw?.toString() ?: ""
    }

    /** The saved copy, before any answer. */
    fun warm(ctx: Context) {
        if (flow.value.loaded) return
        val p = Prefs(ctx)
        val g = p.groupCache.takeIf { it.isNotEmpty() }?.let { runCatching { GroupView.of(JSONObject(it)) }.getOrNull() }
        flow.update {
            // the name saved on this phone ("הדמות שלי") is known before any answer of the server
            it.copy(loaded = g != null || p.groupId.isEmpty() && Api.account(ctx) != null, group = g, me = Api.account(ctx),
                myName = it.myName.ifEmpty { p.myName })
        }
    }

    /**
     * "השם שלי" was saved in "הדמות שלי": the group's screens show it at once, without waiting for the next
     * `GET /v1/me` (spec 05: after a save the figure and the name change everywhere). Nothing is sent from here;
     * the save itself goes to the server through AvatarSync.
     */
    fun nameIs(name: String) = flow.update { it.named(name) }

    /** Asks the server for me and my group. */
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The settings switch changed. Not in a group: nothing to tell. A failure is put right by the next [refresh]. */
    fun walkieChanged(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        if (Prefs(app).groupId.isEmpty()) return
        bg.launch { runCatching { Api.call(app, "PUT", "/v1/me", JSONObject().put("walkie", on)) } }
    }

    suspend fun refresh(ctx: Context): Unit = io {
        val at = mark()
        val me = Api.call(ctx, "GET", "/v1/me")
        val gj = me.optJSONObject("group")
        val g = gj?.let { GroupView.of(it) }
        since(at) { keep(ctx, g, gj) }
        // "מחק הכול" meanwhile: this is the erased account's answer, nothing of it is kept or sent on
        if (at != mark()) return@io
        val removed = if (g == null) Api.call(ctx, "GET", "/v1/group").optString("removed_from").takeIf { it.isNotEmpty() && it != "null" } else null
        // the switch on the phone is the truth for hiding; the server follows it
        val hide = Prefs(ctx).hideMe
        if (me.optBoolean("hidden") != hide) Api.call(ctx, "POST", "/v1/hide", JSONObject().put("on", hide))
        // the same for the walkie-talkie switch: the server sends no voice to someone who switched it off (spec 03)
        val walkie = Prefs(ctx).walkie
        if (me.optBoolean("walkie", true) != walkie) Api.call(ctx, "PUT", "/v1/me", JSONObject().put("walkie", walkie))
        val serverName = me.optString("name").takeUnless { me.isNull("name") } ?: ""
        // a name the server has and this phone does not (given on another phone, or before a reinstall) is kept here too
        // (all of it under [since]: the erased person's name must not be written back into the emptied storage)
        since(at) {
            if (serverName.isNotEmpty() && Prefs(ctx).myName.isEmpty()) MyAvatar.named(ctx, serverName)
            val myName = Prefs(ctx).let { p -> GroupUi.nameAfter(serverName, p.myName, p.profilePending) }
            flow.update {
                it.copy(loaded = true, me = me.getString("account"), myName = myName,
                    group = g, offline = false, removedFrom = removed ?: it.removedFrom, points = if (g == null) emptyMap() else it.points)
            }
        }
    }

    /**
     * Keeps the event line open while the calling screen lives: the whole picture first, then every change.
     * Without signal it marks the state offline and tries again after 2, 4, 8 ... 30 seconds. On a phone whose
     * account moved to another phone it ends: every call fails there at once, and only the person starts an account
     * again (whoever does calls [GroupLine.restart]). The screen then shows "no group", with its two buttons.
     */
    suspend fun listen(ctx: Context) {
        warm(ctx)
        var wait = 2_000L
        while (coroutineContext.isActive) {
            // the events of a line opened for an account that was erased meanwhile are dropped
            val at = mark()
            try {
                refresh(ctx)
                if (flow.value.group == null) {
                    delay(15_000)                                   // a join from another phone shows up anyway
                    continue
                }
                val job = coroutineContext[Job]
                val close = java.util.concurrent.atomic.AtomicReference<() -> Unit>()
                coroutineScope {
                    // cancelled: the connection goes at once, instead of when the blocked read sees the next ping
                    val watcher = launch {
                        try {
                            awaitCancellation()
                        } finally {
                            close.get()?.invoke()
                        }
                    }
                    try {
                        io {
                            Api.stream(ctx, "/v1/group/stream", stop = { job?.isActive != true }, opened = { close.set(it) }) { ev, d -> since(at) { onEvent(ctx, ev, d) } }
                        }
                    } finally {
                        watcher.cancel()
                    }
                }
                wait = 2_000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val f = e as? Api.Fail
                when (ParkedRules.afterFail(f?.status, f?.code)) {
                    LineStep.STOP -> {
                        // not through [since]: the call that learned of the move has reset the state meanwhile, and
                        // nothing of the account that moved is written here
                        flow.update { it.copy(loaded = true, offline = false, group = null, points = emptyMap()) }
                        return
                    }
                    LineStep.RETRY_OFFLINE -> flow.update { it.copy(offline = true, loaded = true) }
                    LineStep.RETRY -> Unit
                }
                delay(wait)
                wait = (wait * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun onEvent(ctx: Context, ev: String, d: JSONObject) {
        when (ev) {
            "snapshot" -> {
                val g = GroupView.of(d.getJSONObject("group"))
                keep(ctx, g, d.getJSONObject("group"))
                val pts = d.optJSONArray("points")
                val v = d.optJSONObject("voice")
                flow.update {
                    it.copy(group = g, offline = false,
                        points = (0 until (pts?.length() ?: 0)).map { i -> Point.of(pts!!.getJSONObject(i)) }.associateBy { p -> p.member },
                        voice = v?.let { x -> Voice(x.getString("id"), x.getString("from"), x.getLong("t"), x.getInt("ms")) })
                }
            }
            "pos" -> Point.of(d).let { p -> flow.update { it.copy(points = it.points + (p.member to p)) } }
            "gone" -> d.getString("member").let { m -> flow.update { it.copy(points = it.points - m) } }
            "members" -> {
                val g = GroupView.of(d)
                keep(ctx, g, d)
                flow.update { s -> s.copy(group = g, points = s.points.filterKeys { k -> g.members.any { it.id == k && !it.hidden } }) }
            }
            // speaker null: the floor was given back (a cancelled message)
            "floor" -> flow.update { it.copy(speaker = d.optString("speaker").takeUnless { d.isNull("speaker") || it.isEmpty() }, speakerUntil = d.optLong("until")) }
            "voice" -> flow.update { it.copy(speaker = null, voice = Voice(d.getString("id"), d.getString("from"), d.getLong("t"), d.getInt("ms"))) }
            "bye" -> {
                keep(ctx, null, null)
                flow.update { it.copy(group = null, points = emptyMap()) }
            }
        }
    }

    // ---- actions. Each throws Api.Fail; the screen shows its Hebrew text.

    suspend fun setName(ctx: Context, name: String): Unit = io {
        val at = mark()
        Api.call(ctx, "PUT", "/v1/me", JSONObject().put("name", name))
        since(at) {
            flow.update { it.named(name) }
            // the same name is "השם שלי" of the avatar screen from now on, without waiting for GET /v1/me
            MyAvatar.named(ctx, name)
        }
    }

    suspend fun create(ctx: Context, name: String): Unit = io {
        val at = mark()
        val g = Api.call(ctx, "POST", "/v1/groups", JSONObject().put("name", name))
        since(at) {
            keep(ctx, GroupView.of(g), g)
            flow.update { it.copy(group = GroupView.of(g), removedFrom = null) }
        }
    }

    /** The confirmation of an invite: the group, whether it is full, and the group the join would leave. */
    suspend fun preview(ctx: Context, code: String): Triple<GroupView, Boolean, String?> = io {
        val j = Api.call(ctx, "GET", "/v1/invite/" + codeOf(code))
        Triple(GroupView.of(j), j.optBoolean("full"), j.optString("leaves").takeIf { !j.isNull("leaves") && it.isNotEmpty() })
    }

    suspend fun join(ctx: Context, code: String): Unit = io {
        val at = mark()
        val g = Api.call(ctx, "POST", "/v1/join", JSONObject().put("code", codeOf(code)))
        since(at) {
            keep(ctx, GroupView.of(g), g)
            flow.update { it.copy(group = GroupView.of(g), removedFrom = null, points = emptyMap()) }
        }
    }

    suspend fun leave(ctx: Context) = io {
        Prefs(ctx).groupId = ""                                    // the phone stops sending at once
        Api.call(ctx, "POST", "/v1/group/leave")
        keep(ctx, null, null)
        flow.update { it.copy(group = null, points = emptyMap()) }
    }

    suspend fun rename(ctx: Context, name: String) = io { Api.call(ctx, "POST", "/v1/group/rename", JSONObject().put("name", name)) }

    suspend fun remove(ctx: Context, member: String) = io { Api.call(ctx, "POST", "/v1/group/remove", JSONObject().put("account", member)) }

    /** A fresh invite code (the old one stops working). */
    suspend fun invite(ctx: Context): String = io { Api.call(ctx, "POST", "/v1/group/invite").getString("code") }

    /** "הסתר אותי": the phone stops at once; the server is told now or with the next refresh. */
    suspend fun setHidden(ctx: Context, on: Boolean) {
        Prefs(ctx).hideMe = on
        flow.update { s -> s.copy(group = s.group?.let { g -> g.copy(members = g.members.map { if (it.id == s.me) it.copy(hidden = on) else it }) }) }
        try {
            io { Api.call(ctx, "POST", "/v1/hide", JSONObject().put("on", on)) }
        } catch (f: Api.Fail) {
            if (f.status != 0) throw f
        }
    }

    fun seenRemoved() = flow.update { it.copy(removedFrom = null) }

    /** The six characters at the end of an invite link, or the code itself. */
    fun codeOf(s: String): String = s.trim().filter { it.isLetterOrDigit() }.takeLast(6).uppercase()

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
}
