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
import app.skiin.net.Api
import app.skiin.net.ints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
                if (f.status != 0) {
                    // a refusal that trying again cannot change (the server's rules): the save stays on the phone
                    Log.w(TAG, "profile refused: ${f.status} ${f.code}")
                    Prefs(ctx).profilePending = false
                    return
                }
            } catch (e: Exception) {
                Log.w(TAG, "profile sync: $e")
            }
            if (offlineNote && !told && Prefs(ctx).profilePending) {
                told = true
                ui.post { Toast.makeText(ctx, R.string.av_saved_offline, Toast.LENGTH_LONG).show() }
            }
            attempt++
            delay(AvatarMerge.retryMs(attempt))
        }
    }

    private fun once(ctx: Context) {
        val p = Prefs(ctx)
        // a save made while one was on its way is sent after it: only the last one counts
        while (p.profilePending) push(ctx, p)
        if (!pulled && Api.account(ctx) != null) pull(ctx, p)
        pulled = true
    }

    private fun push(ctx: Context, p: Prefs) {
        val ms = p.myAvatarMs
        val name = p.myName
        val avatar = Avatar.decode(p.myAvatar)
        val body = JSONObject()
        if (name.isNotEmpty()) body.put("name", name)
        if (avatar != null) body.put("avatar", JSONArray(avatar.codes())).put("avatar_t", ms)
        val r = Api.call(ctx, "PUT", "/v1/me", body)
        MyAvatar.accountIs(Api.account(ctx))
        // the server kept a later figure (saved on another phone): it is the one to show
        val newer = Avatar.fromCodes(r.optJSONArray("avatar").ints())
        if (newer != null && p.myAvatarMs == ms) MyAvatar.adopt(ctx, name, newer, r.optLong("avatar_t"))
        else if (p.myAvatarMs == ms) p.profilePending = false
        pulled = true                                 // what the server has is now known
    }

    private fun pull(ctx: Context, p: Prefs) {
        val me = Api.call(ctx, "GET", "/v1/me")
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
