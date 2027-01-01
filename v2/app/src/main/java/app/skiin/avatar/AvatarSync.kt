package app.skiin.avatar

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.AvatarMerge
import app.skiin.core.avatar.AvatarRules
import app.skiin.net.Api
import app.skiin.net.ints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Takes my name and figure to the server and back (spec 05, "נתונים ושרת"): a save is sent at once, and without
 * signal it waits in a queue of one, so only the last save goes (`PUT /v1/me` with `avatar_t`, the time of the save:
 * the server keeps the later one and gives back its own when it is newer). Once per run of the app, a phone with an
 * account asks the server for the saved figure, which a new phone or a reinstall then takes. The group sees the
 * change through the server's `members` event; nothing else is needed here.
 */
object AvatarSync {
    private const val TAG = "SkiInAvatar"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private var job: Job? = null
    @Volatile private var pulled = false

    /**
     * One exchange with the server at a time. Cancelling a job does not stop a call that is already on its way
     * (blocking IO), so without this two saves could be in flight together and the earlier name land last.
     */
    private val gate = Any()

    /** Goes up at every [reset]: an answer that comes back for a profile that was erased meanwhile is dropped. */
    @Volatile private var epoch = 0

    /**
     * After "שמור": sends now, and keeps trying until the server has it. [offlineNote] shows the spec's short note
     * once when the save could not be sent now ("נשמר. החברים יראו את הדמות החדשה כשתחזור קליטה").
     */
    @Synchronized
    fun saved(ctx: Context, offlineNote: Boolean = true) {
        job?.cancel()
        job = scope.launch { run(ctx.applicationContext, offlineNote) }
    }

    /** When the app opens: what waits is sent, and the server's figure is fetched once. Does nothing when busy. */
    @Synchronized
    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        if (!Prefs(app).profilePending && (pulled || Api.account(app) == null)) return   // no account is made for this
        job = scope.launch { run(app, offlineNote = false) }
    }

    /**
     * After "שחזור מגיבוי" and "סנכרון" brought days down: the figure kept with the account is asked for again, so
     * a phone that was just moved to an old account shows its figure with its days (spec 05: "מגיע מהשרת: הדמות
     * השמורה בעת שחזור"). A figure this phone saved later stays ([AvatarMerge.serverWins]). Only for a phone that
     * has an account: none is made for this. A job that already runs asks when its turn comes.
     */
    @Synchronized
    fun restored(ctx: Context) {
        val app = ctx.applicationContext
        if (Api.account(app) == null) return
        pulled = false
        if (job?.isActive == true) return
        job = scope.launch { run(app, offlineNote = false) }
    }

    /**
     * "מחק הכול": nothing waits for the server any more, and the next [start] asks it again. A call already on its
     * way cannot be stopped; its answer is dropped ([epoch]) instead of being written back to the phone.
     */
    @Synchronized
    fun reset() {
        epoch++
        job?.cancel()
        job = null
        pulled = false
    }

    private suspend fun run(ctx: Context, offlineNote: Boolean) {
        var attempt = 0
        var told = false
        while (true) {
            try {
                once(ctx)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (f: Api.Fail) {
                if (AvatarMerge.givesUp(f.status)) {
                    // a refusal that trying again cannot change (the server's rules): the save stays on the phone
                    Log.w(TAG, "profile refused: ${f.status} ${f.code}")
                    Prefs(ctx).profilePending = false
                    return
                }
                // no answer, or a server that is down or busy (5xx, 408, 429): the save keeps waiting
                if (f.status != 0) Log.w(TAG, "profile not taken now: ${f.status} ${f.code}")
            } catch (e: Exception) {
                Log.w(TAG, "profile sync: $e")
            }
            // a job replaced by a later save ends here: the later one tells the user and tries again
            currentCoroutineContext().ensureActive()
            if (offlineNote && !told && Prefs(ctx).profilePending) {
                told = true
                ui.post { Toast.makeText(ctx, R.string.av_saved_offline, Toast.LENGTH_LONG).show() }
            }
            attempt++
            delay(AvatarMerge.retryMs(attempt))
        }
    }

    private fun once(ctx: Context) = synchronized(gate) {
        val p = Prefs(ctx)
        val at = epoch
        // a save made while one was on its way is sent after it: only the last one counts
        while (p.profilePending) push(ctx, p, at)
        if (!pulled && Api.account(ctx) != null) pull(ctx, p, at)
        current(at)
        pulled = true
    }

    /** Stops the job when the profile was erased ([reset]) since it read [at]. */
    private fun current(at: Int) {
        if (at != epoch) throw CancellationException("profile erased")
    }

    private fun push(ctx: Context, p: Prefs, at: Int) {
        val ms = p.myAvatarMs
        val name = p.myName
        val avatar = Avatar.decode(p.myAvatar)
        val body = JSONObject()
        // A name that breaks the rule was given before the rule was checked everywhere: the server either has it
        // already or would refuse the whole call, and the figure that travels with it would never arrive.
        if (AvatarRules.cleanName(name) == name) body.put("name", name)
        if (avatar != null) body.put("avatar", JSONArray(avatar.codes())).put("avatar_t", ms)
        current(at)
        val r = Api.call(ctx, "PUT", "/v1/me", body)
        current(at)
        MyAvatar.accountIs(Api.account(ctx))
        // the server kept a later figure (saved on another phone): it is the one to show
        val newer = Avatar.fromCodes(r.optJSONArray("avatar").ints())
        if (newer != null && p.myAvatarMs == ms) MyAvatar.adopt(ctx, name, newer, r.optLong("avatar_t"))
        else if (p.myAvatarMs == ms) p.profilePending = false
        pulled = true                                 // what the server has is now known
    }

    private fun pull(ctx: Context, p: Prefs, at: Int) {
        val me = Api.call(ctx, "GET", "/v1/me")
        current(at)
        MyAvatar.accountIs(me.optString("account").ifEmpty { null })
        val server = Avatar.fromCodes(me.optJSONArray("avatar").ints())
        val serverMs = if (me.isNull("avatar_t")) null else me.optLong("avatar_t")
        val serverName = if (me.isNull("name")) "" else me.optString("name")
        if (p.profilePending) return                 // saved meanwhile: that save is sent next and wins
        val name = p.myName.ifEmpty { serverName }
        if (server != null && AvatarMerge.serverWins(p.myAvatarMs, true, serverMs)) MyAvatar.adopt(ctx, name, server, serverMs ?: 0L)
        else if (name != p.myName) MyAvatar.adopt(ctx, name, Avatar.decode(p.myAvatar), p.myAvatarMs)   // only the name is new
    }
}
