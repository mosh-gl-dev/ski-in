package app.skiin.account

import android.content.Context
import android.content.SharedPreferences
import app.skiin.Prefs
import app.skiin.net.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.MessageDigest

/** When the acceptance of the terms goes to the server, apart from the phone, for the tests. */
object TermsSyncRules {
    /**
     * Is `PUT /v1/me/terms` due: the privacy screen was confirmed ([acceptedMs], [version] of the document), the
     * phone has an account that did not move away, and this account was not told of this version yet ([sent] is the
     * [mark] of the last one the server took).
     */
    fun due(account: String?, parked: Boolean, version: Int, acceptedMs: Long, sent: String?): Boolean =
        account != null && !parked && version > 0 && acceptedMs > 0 && sent != mark(account, version)

    /**
     * What the phone remembers of a sent acceptance: the account and the version, as a digest, so the note does not
     * hold the account id.
     */
    fun mark(account: String, version: Int): String =
        MessageDigest.getInstance("SHA-256").digest("$account|$version".toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}

/**
 * The acceptance of the terms kept in the account (spec 12, the table of what is kept: "אישור תנאים: שעת האישור
 * וגרסת המסמך", sent "בפעם הראשונה שיש חשבון אחרי האישור במסך הפרטיות"; `PUT /v1/me/terms` in v2/server/README.md).
 * Sent once for each version an account accepted, with the time the privacy screen was confirmed. No account is
 * made for it: it goes at the start of the app and when the phone gets an account (made, or moved to this phone).
 */
object TermsSync {
    private const val SP = "skiin.terms.sync"
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Kept in a field: the system holds such listeners weakly. */
    private val listeners = ArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    /** Once, at the start of the process: sends what is due now, and again when the account or the consent changes. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (listeners.isEmpty()) {
            for ((file, keys) in listOf("skiin.net" to setOf("account", "parked"), "skiin" to setOf("privacyAcceptedMs", "privacyTermsVersion"))) {
                val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || key in keys) resend(app) }
                listeners.add(l)
                app.getSharedPreferences(file, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(l)
            }
        }
        resend(app)
    }

    /** Sends the acceptance when it is due; returns at once. */
    fun resend(ctx: Context) {
        val app = ctx.applicationContext
        bg.launch { runCatching { send(app) } }
    }

    @Synchronized
    private fun send(ctx: Context) {
        val prefs = Prefs(ctx)
        val account = Api.account(ctx)
        val version = prefs.privacyTermsVersion
        val at = prefs.privacyAcceptedMs
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        if (account == null || !TermsSyncRules.due(account, Api.parked(ctx), version, at, sp.getString("sent", null))) return
        Api.call(ctx, "PUT", "/v1/me/terms", JSONObject().put("version", version.toString()).put("t", at))
        // "מחק הכול" while the call was on its way: the answer is of an account the phone has left
        if (Api.account(ctx) == account) sp.edit().putString("sent", TermsSyncRules.mark(account, version)).apply()
    }
}
