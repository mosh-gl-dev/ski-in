package app.skiin.group

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.skiin.Prefs
import app.skiin.net.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

/** Where the talk button is. [Failed] keeps the message on the phone until "שלח שוב", "מחק" or a new recording. */
enum class Talk { Idle, Asking, Recording, Sending, Failed }

/** A line under the button that goes away by itself. */
enum class WalkieNote { NoSignal, TooShort, Cancelled, MicBusy, Error }

/** The group's last voice message, as the strip shows it. [heard] is false until it was played on this phone. */
data class LastVoice(val id: String, val from: String, val name: String, val t: Long, val ms: Int, val mine: Boolean, val heard: Boolean)

data class WalkieUi(
    val talk: Talk = Talk.Idle,
    /** [SystemClock.elapsedRealtime] when the recording started: the running clock counts from it. */
    val recSince: Long = 0L,
    val note: WalkieNote? = null,
    /** The name of whoever holds the floor or is being heard now ("[שם] מדבר"); "" when the name is not known. */
    val speaking: String? = null,
    val last: LastVoice? = null,
    val playing: Boolean = false,
)

/**
 * The walkie-talkie (spec 05, "ווקי-טוקי"): the floor, the recording, the send with its retries, the fetch of a new
 * message and its playing. One holder for the whole app, so a send that is retrying or a message that is playing
 * goes on when the group screen is left. Everything runs on the main thread; the server calls go to the IO pool.
 *
 * A new message is noticed through [GroupRepo.state], which the server's event line feeds only while the group
 * screen is open: so a message plays by itself only on that screen.
 */
object Walkie {
    private val flow = MutableStateFlow(WalkieUi())
    val state: StateFlow<WalkieUi> get() = flow

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var app: Context? = null
    private lateinit var phone: WalkiePhone
    private lateinit var recorder: WalkieRecorder
    private lateinit var player: WalkiePlayer

    private var group = GroupUi()
    private var held = false
    private var slide = 0f
    private var press: Job? = null
    private var ticker: Job? = null
    private var sender: Job? = null
    private var fetching = false
    private var fetchTriedAt = Long.MIN_VALUE / 2
    /** The voice id of [GroupRepo.state] that was dealt with, so an old one is not fetched again. */
    private var handledVoice: String? = null
    private var speakerId: String? = null
    private var speakerUntil = 0L
    private var speakerSeenAt = 0L
    /** Who the server named when it refused the floor, and until when (elapsed time). */
    private var refusedName: String? = null
    private var refusedUntil = 0L
    /**
     * Wall time of the first [attach] in this process. A message sent before it came while the app was closed: spec
     * 05 lets it play only from the strip ("כשהאפליקציה סגורה ואין הקלטה, ההודעה מושמעת רק מרצועת הודעה אחרונה"),
     * so opening the app does not play it by itself. One that came later while there was no reception still does.
     */
    private var followingSince = Long.MAX_VALUE
    /** Whether what [player] plays came in by itself just now (see [play]). */
    private var playingIncoming = false
    private var expiry: Job? = null
    private var noteJob: Job? = null

    private fun sp(ctx: Context) = ctx.getSharedPreferences("skiin.walkie", Context.MODE_PRIVATE)
    private fun recFile(ctx: Context) = File(ctx.filesDir, "walkie/rec.m4a")
    /** The message that is being sent or failed to be: kept in the app's files so that it outlives a restart. */
    private fun pendingFile(ctx: Context) = File(ctx.filesDir, "walkie/pending.m4a")
    /** The group's last message: a cache file, as the server keeps it anyway for 24 hours. */
    private fun lastFile(ctx: Context) = File(ctx.cacheDir, "walkie/last")

    /**
     * Starts following the group, once per run of the app: the floor of others, a new message (fetched, and played
     * when it may be), a change of group. Picks up a message that failed before the app was closed. The messages come
     * only while someone holds the group line ([GroupLine]): a screen, or the recording at a site.
     */
    fun attach(context: Context) {
        val ctx = context.applicationContext
        scope.launch {
            if (app != null) return@launch
            app = ctx
            followingSince = System.currentTimeMillis()
            phone = WalkiePhone(ctx)
            recorder = WalkieRecorder(ctx)
            player = WalkiePlayer(ctx) { publish() }
            loadLast(ctx)
            if (flow.value.talk == Talk.Idle && pendingFile(ctx).exists()) flow.value = flow.value.copy(talk = Talk.Failed)
            GroupRepo.state.collect { onGroup(ctx, it) }
        }
    }

    // ---- the button

    /** The finger came down. Someone else speaking answers at once with a double vibration. */
    fun down() {
        val ctx = app ?: return
        clearNote()
        val s = flow.value
        if (s.talk == Talk.Sending || s.talk == Talk.Asking || s.talk == Talk.Recording) return
        if (s.speaking != null) {
            phone.buzz(Buzz.Busy)
            return
        }
        if (player.playing) player.stop()                       // a replay from the strip gives way
        held = true
        slide = 0f
        val downAt = SystemClock.elapsedRealtime()
        press = scope.launch {
            delay(WalkieRules.HOLD_MS)
            if (held && WalkieRules.startsRecording(SystemClock.elapsedRealtime() - downAt)) ask(ctx)
        }
    }

    /** The finger moved [downDp] below where it came down. */
    fun move(downDp: Float) {
        slide = downDp
        if (!held || !WalkieRules.cancels(downDp)) return
        held = false
        when (flow.value.talk) {
            Talk.Recording -> {
                ticker?.cancel()
                recorder.stop()
                app?.let { recFile(it).delete() }
                flow.value = flow.value.copy(talk = rest())
                note(WalkieNote.Cancelled)
            }
            Talk.Asking -> note(WalkieNote.Cancelled)          // the answer finds no finger and records nothing
            else -> press?.cancel()
        }
    }

    /** The finger left the button, or the touch was taken away. */
    fun up() {
        if (!held) return
        held = false
        when (flow.value.talk) {
            Talk.Recording -> finish()
            Talk.Asking -> {}                                   // the answer finds no finger and records nothing
            else -> press?.cancel()                             // under 300 ms: nothing at all
        }
    }

    private suspend fun ask(ctx: Context) {
        flow.value = flow.value.copy(talk = Talk.Asking)
        val call = scope.async(Dispatchers.IO) {
            try {
                Api.call(ctx, "POST", "/v1/group/floor", readMs = WalkieRules.FLOOR_WAIT_MS.toInt())
            } catch (e: Exception) {
                e
            }
        }
        // a blocking call cannot be cut short, so the wait is on the answer and not on the call
        val answer = withTimeoutOrNull(WalkieRules.FLOOR_WAIT_MS) { call.await() }
        when {
            answer == null || answer is Api.Fail && answer.status == 0 -> {
                flow.value = flow.value.copy(talk = rest())
                note(WalkieNote.NoSignal)
                // the answer may still come, and grant a floor nobody will use: give it back
                if (answer == null) scope.launch { if ((call.await() as? JSONObject)?.optBoolean("granted") == true) release(ctx) }
            }
            answer !is JSONObject -> {
                Log.w("SkiIn", "walkie floor: $answer")
                flow.value = flow.value.copy(talk = rest())
                note(WalkieNote.Error)
            }
            !answer.optBoolean("granted") -> {
                phone.buzz(Buzz.Busy)
                val until = answer.optLong("until") - System.currentTimeMillis()
                refusedName = answer.optString("speaker_name").takeUnless { answer.isNull("speaker_name") }
                    ?: nameOf(answer.optString("speaker"))
                refusedUntil = SystemClock.elapsedRealtime() + until.coerceIn(0, WalkieRules.FLOOR_MS)
                flow.value = flow.value.copy(talk = rest())
                publish()
            }
            !held -> {                                          // let go while the server answered
                flow.value = flow.value.copy(talk = rest())
                release(ctx)
            }
            !recorder.start(recFile(ctx)) -> {
                flow.value = flow.value.copy(talk = rest())
                note(WalkieNote.MicBusy)
                release(ctx)
            }
            else -> {
                phone.buzz(Buzz.Start)
                val since = SystemClock.elapsedRealtime()
                flow.value = flow.value.copy(talk = Talk.Recording, recSince = since)
                ticker = scope.launch {
                    var warned = false
                    while (true) {
                        when (WalkieRules.tick(SystemClock.elapsedRealtime() - since, warned)) {
                            WalkieRules.Tick.Warn -> {
                                warned = true
                                phone.buzz(Buzz.Warn)
                            }
                            WalkieRules.Tick.Stop -> {
                                held = false
                                finish()
                                return@launch
                            }
                            WalkieRules.Tick.None -> {}
                        }
                        delay(100)
                    }
                }
            }
        }
    }

    /** The recording ends: at release, or by itself at 30 s. */
    private fun finish() {
        val ctx = app ?: return
        ticker?.cancel()
        val ms = SystemClock.elapsedRealtime() - flow.value.recSince
        val sound = recorder.stop()
        val rec = recFile(ctx)
        val out = if (sound) WalkieRules.onRelease(ms, slide) else WalkieRules.Release.TooShort
        if (out != WalkieRules.Release.Send) {
            rec.delete()
            release(ctx)
            flow.value = flow.value.copy(talk = rest())
            note(if (out == WalkieRules.Release.Cancelled) WalkieNote.Cancelled else WalkieNote.TooShort)
            return
        }
        // the new message takes the place of one that failed before
        val pending = pendingFile(ctx)
        pending.delete()
        if (!rec.renameTo(pending) && !runCatching { rec.copyTo(pending, overwrite = true); rec.delete() }.isSuccess) {
            flow.value = flow.value.copy(talk = rest())
            note(WalkieNote.Error)
            return
        }
        sp(ctx).edit().putLong("pendingMs", WalkieRules.lengthHeader(ms)).apply()
        send()
    }

    /** The floor goes back at once, so the others need not wait its 35 s. Best effort: it runs out by itself anyway. */
    private fun release(ctx: Context) {
        scope.launch(Dispatchers.IO) { runCatching { Api.call(ctx, "DELETE", "/v1/group/floor") } }
    }

    // ---- sending

    /** "שלח שוב". */
    fun retry() {
        val ctx = app ?: return
        if (flow.value.talk != Talk.Failed) return
        if (pendingFile(ctx).exists()) send() else flow.value = flow.value.copy(talk = Talk.Idle)   // nothing left to send
    }

    /** The settings switch went off: a message that is playing stops (spec 05: "הודעות לא מושמעות"). */
    fun switchedOff() {
        if (app != null && player.playing) player.stop()
    }

    /** "מחק": the message that did not go is thrown away. */
    fun delete() {
        val ctx = app ?: return
        if (flow.value.talk != Talk.Failed) return
        pendingFile(ctx).delete()
        sp(ctx).edit().remove("pendingMs").apply()
        flow.value = flow.value.copy(talk = Talk.Idle)
    }

    private fun send() {
        val ctx = app ?: return
        val file = pendingFile(ctx)
        val ms = sp(ctx).getLong("pendingMs", WalkieRules.MIN_MS)
        flow.value = flow.value.copy(talk = Talk.Sending)
        sender?.cancel()
        sender = scope.launch {
            val first = SystemClock.elapsedRealtime()
            var failed = 0
            while (true) {
                val id = withContext(Dispatchers.IO) { attempt(ctx, file, ms) }
                if (id != null) {
                    sent(ctx, file, id, ms)
                    return@launch
                }
                failed++
                val at = WalkieRules.retryAt(failed) ?: break
                delay(first + at - SystemClock.elapsedRealtime())
            }
            flow.value = flow.value.copy(talk = Talk.Failed)
        }
    }

    /** One try; the message id, or null. A floor that ran out during the retries (35 s) is asked for again. */
    private fun attempt(ctx: Context, file: File, ms: Long): String? {
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            return null
        }
        fun upload() = Api.upload(ctx, "/v1/group/voice", bytes, WalkieRecorder.MIME, mapOf("X-Duration-Ms" to ms.toString()))
            .optString("id").takeIf { it.isNotEmpty() }
        return try {
            upload()
        } catch (f: Api.Fail) {
            if (f.code != "no_floor") return null
            try {
                if (Api.call(ctx, "POST", "/v1/group/floor").optBoolean("granted")) upload() else null
            } catch (e: Exception) {
                null
            }
        } catch (e: Exception) {
            Log.w("SkiIn", "walkie send", e)
            null
        }
    }

    /** The server has it: it becomes the group's last message here too (the server does not echo it back to me). */
    private fun sent(ctx: Context, file: File, id: String, ms: Long) {
        val last = lastFile(ctx)
        last.parentFile?.mkdirs()
        last.delete()
        // a failed copy must not crash the main thread: the strip then simply has no file to replay
        if (!file.renameTo(last)) runCatching { file.copyTo(last, overwrite = true) }.also { file.delete() }
        handledVoice = group.voice?.id
        val me = group.me ?: ""
        keepLast(ctx, LastVoice(id, me, group.myName, System.currentTimeMillis(), ms.toInt(), mine = true, heard = true))
        sp(ctx).edit().remove("pendingMs").apply()
        flow.value = flow.value.copy(talk = Talk.Idle)
        publish()
    }

    // ---- hearing

    /** The play button of the strip: plays the last message, or stops it. */
    fun playOrStop() {
        val ctx = app ?: return
        if (player.playing) {
            player.stop()
            return
        }
        val l = flow.value.last ?: return
        if (!Prefs(ctx).walkie || flow.value.talk == Talk.Recording) return
        play(ctx, l, incoming = false)
    }

    /**
     * [incoming]: it plays by itself as it arrived, which is "[שם] מדבר" and blocks the button (spec 05). A replay
     * from the strip is not: a press stops it and records, so that the answer to it is not held up.
     */
    private fun play(ctx: Context, l: LastVoice, incoming: Boolean) {
        playingIncoming = incoming
        if (!player.play(lastFile(ctx))) return
        if (!l.heard) {
            sp(ctx).edit().putString("heard", l.id).apply()
            flow.value = flow.value.copy(last = l.copy(heard = true))
        }
        publish()
    }

    private fun onGroup(ctx: Context, g: GroupUi) {
        group = g
        if (g.speaker != speakerId || g.speakerUntil != speakerUntil) {
            speakerId = g.speaker
            speakerUntil = g.speakerUntil
            speakerSeenAt = SystemClock.elapsedRealtime()
        }
        val last = flow.value.last
        // a message of another group, or of a group that I left, is not shown
        if (last != null && g.loaded && (g.group?.id ?: "") != sp(ctx).getString("group", null) && (g.group != null || !g.offline)) dropLast(ctx)
        // kept for 24 hours only, also when the app stays alive that long (loadLast checks it only at start)
        else if (last != null && System.currentTimeMillis() - last.t > WalkieRules.KEEP_MS) dropLast(ctx)
        if (g.loaded && g.group == null && !g.offline && flow.value.talk == Talk.Failed) {
            pendingFile(ctx).delete()
            sp(ctx).edit().remove("pendingMs").apply()
            flow.value = flow.value.copy(talk = Talk.Idle)
        }
        val v = g.voice
        val now = SystemClock.elapsedRealtime()
        if (v != null && v.id != handledVoice && v.id != flow.value.last?.id && !fetching && now - fetchTriedAt > REFETCH_MS && Prefs(ctx).walkie) {
            fetch(ctx, v)
        }
        publish()
    }

    /** Brings the message file down; then plays it when the phone may (rule 14), or vibrates once when it is silent. */
    private fun fetch(ctx: Context, v: Voice) {
        fetching = true
        fetchTriedAt = SystemClock.elapsedRealtime()
        scope.launch {
            try {
                var none = false
                val got = withContext(Dispatchers.IO) {
                    try {
                        val d = Api.download(ctx, "/v1/group/voice")
                        if (d == null) none = true
                        d?.also { (bytes, _) ->
                            // written beside and moved in, so a replay of the old message still reads a whole file
                            val f = lastFile(ctx)
                            val tmp = File(f.parentFile, "last.tmp")
                            tmp.parentFile?.mkdirs()
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(f)) tmp.copyTo(f, overwrite = true).also { tmp.delete() }
                        }
                    } catch (e: Exception) {
                        if (e !is Api.Fail || e.status != 0) Log.w("SkiIn", "walkie fetch", e)
                        null
                    }
                }
                if (got == null) {
                    if (none) handledVoice = v.id                   // 204: gone on the server (24 h), not asked again
                    return@launch
                }
                fun head(k: String) = got.second.entries.firstOrNull { it.key.equals(k, ignoreCase = true) }?.value
                val id = head("X-Voice-Id") ?: v.id
                val from = head("X-From") ?: v.from
                val me = group.me
                val l = LastVoice(
                    id, from, nameOf(from), head("X-T")?.toLongOrNull() ?: v.t, head("X-Duration-Ms")?.toIntOrNull() ?: v.ms,
                    mine = from == me, heard = from == me || id == sp(ctx).getString("heard", null),
                )
                handledVoice = v.id
                keepLast(ctx, l)
                if (l.heard) return@launch
                val s = flow.value
                when {
                    !WalkieRules.autoplay(System.currentTimeMillis() - l.t) -> {}      // stays "לא נשמעה"
                    l.t < followingSince -> {}                                         // came while the app was closed
                    !Prefs(ctx).walkie -> {}                                           // switched off during the fetch
                    // a replay from the strip gives way to the new message (player.play stops it)
                    s.talk == Talk.Asking || s.talk == Talk.Recording || player.playing && playingIncoming -> {}
                    phone.silent -> phone.buzz(Buzz.Arrived)
                    phone.inCall -> {}
                    else -> play(ctx, l, incoming = true)
                }
            } finally {
                fetching = false
            }
        }
    }

    private fun keepLast(ctx: Context, l: LastVoice) {
        val e = sp(ctx).edit().putString("id", l.id).putString("from", l.from).putString("name", l.name).putLong("t", l.t)
            .putInt("ms", l.ms).putBoolean("mine", l.mine).putString("group", group.group?.id ?: "")
        if (l.heard) e.putString("heard", l.id)
        e.apply()
        flow.value = flow.value.copy(last = l)
    }

    private fun loadLast(ctx: Context) {
        val p = sp(ctx)
        val id = p.getString("id", null) ?: return
        val t = p.getLong("t", 0)
        if (System.currentTimeMillis() - t > WalkieRules.KEEP_MS || !lastFile(ctx).exists()) {
            dropLast(ctx)
            return
        }
        val mine = p.getBoolean("mine", false)
        flow.value = flow.value.copy(
            last = LastVoice(id, p.getString("from", "") ?: "", p.getString("name", "") ?: "", t, p.getInt("ms", 0), mine,
                heard = mine || p.getString("heard", null) == id),
        )
    }

    private fun dropLast(ctx: Context) {
        if (player.playing) player.stop()
        lastFile(ctx).delete()
        sp(ctx).edit().remove("id").remove("from").remove("name").remove("t").remove("ms").remove("mine").remove("group").apply()
        flow.value = flow.value.copy(last = null)
    }

    // ---- what the card shows

    /** The name in the group now; else the one kept with the last message (its sender may have left since); else "". */
    private fun nameOf(id: String?): String {
        val now = if (id != null && id == group.me) group.myName else group.group?.members?.firstOrNull { it.id == id }?.name
        return now?.takeIf { it.isNotEmpty() } ?: flow.value.last?.takeIf { it.from == id }?.name ?: ""
    }

    private fun rest() = if (app?.let { pendingFile(it).exists() } == true) Talk.Failed else Talk.Idle

    /** Works out "[שם] מדבר" again, and when it ends by itself. */
    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        val last = flow.value.last
        val playing = app != null && player.playing
        val floorBy = speakerId?.takeIf { it != group.me && WalkieRules.floorHeld(now - speakerSeenAt) }
        val speaking = when {
            playing && playingIncoming && last != null && !last.mine -> nameOf(last.from)
            floorBy != null -> nameOf(floorBy)
            refusedName != null && now < refusedUntil -> refusedName
            else -> null
        }
        flow.value = flow.value.copy(speaking = speaking, playing = playing, last = last?.let { it.copy(name = nameOf(it.from)) })
        val ends = listOfNotNull(floorBy?.let { speakerSeenAt + WalkieRules.FLOOR_MS }, refusedUntil.takeIf { it > now }).minOrNull()
        expiry?.cancel()
        if (ends != null) expiry = scope.launch {
            delay(ends - now)
            publish()
        }
    }

    private fun note(n: WalkieNote) {
        flow.value = flow.value.copy(note = n)
        noteJob?.cancel()
        noteJob = scope.launch {
            delay(NOTE_MS)
            flow.value = flow.value.copy(note = null)
        }
    }

    private fun clearNote() {
        noteJob?.cancel()
        if (flow.value.note != null) flow.value = flow.value.copy(note = null)
    }

    /** How long a note under the button stays. */
    private const val NOTE_MS = 4_000L
    /** A message that could not be fetched is tried again with a later change of the group, not sooner than this. */
    private const val REFETCH_MS = 10_000L
}
