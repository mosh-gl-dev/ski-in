package app.skiin.settings

import android.content.Context
import app.skiin.Prefs
import app.skiin.net.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The notification switches kept in the account (spec 11, "מה שמור בשרת לכל חשבון": which notification switches are
 * off; spec 12: `POST /v1/push-token` keeps the kinds that are on). Sent without the push address, which the server
 * then keeps as it is. Sent on every change and again at the start of the app until the server took the last set, so
 * a change made without signal is not lost. No account is made only for this: before the first call that made one,
 * there is nothing to keep the switches in, and the next start sends them.
 */
object NoteSync {
    private const val SP = "skiin.notes.sync"
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun changed(ctx: Context) {
        val app = ctx.applicationContext
        bg.launch { send(app) }
    }

    /** For the start of the app: what did not reach the server goes now. */
    fun resend(ctx: Context) = changed(ctx)

    /** How many switches the server keeps as off: those of the last set it took from this account. */
    fun offOnServer(ctx: Context): Int =
        NoteSwitch.offIn(ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("sent", null), Api.account(ctx))

    @Synchronized
    private fun send(ctx: Context) {
        val acc = Api.account(ctx) ?: return
        val prefs = Prefs(ctx)
        val kinds = NoteSwitch.kindsOn { prefs.note(it) }
        val mark = acc + "|" + kinds.joinToString(",")
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        if (sp.getString("sent", null) == mark) return
        runCatching { Api.call(ctx, "POST", "/v1/push-token", JSONObject().put("kinds", JSONArray(kinds))) }
            .onSuccess { sp.edit().putString("sent", mark).apply() }
    }
}
