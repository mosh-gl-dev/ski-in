package app.skiin.account

import android.content.Context
import app.skiin.Prefs
import app.skiin.net.Api
import app.skiin.rec.RecordingService
import app.skiin.settings.AppUnits
import app.skiin.transfer.PhoneDays
import app.skiin.transfer.TransferPrefs
import app.skiin.ui.HistoryHub

/** "מה שמור עליי בשרת" (spec 11): a count for each kind, as `GET /v1/me/stored` gives it. */
data class Stored(
    val name: Int, val avatar: Int, val group: Int, val backupDays: Int, val proposals: Int, val points: Int, val push: Int,
)

/** What "החשבון שלי" shows of the account on the server. */
data class AccountInfo(val name: String?, val backupDays: Int)

/**
 * The account as "החשבון שלי" sees it (v2/server/README.md, "The contract" and "The user's own data"). Blocking calls
 * that throw [Api.Fail]; run them off the main thread. The account itself is made and kept by net/Api.kt.
 */
object AccountData {
    fun info(ctx: Context): AccountInfo {
        val me = Api.call(ctx, "GET", "/v1/me")
        val name = me.optString("name").takeIf { !me.isNull("name") && it.isNotBlank() }
        val days = Api.call(ctx, "GET", "/v1/me/stored").optInt("backup_days")
        return AccountInfo(name, days)
    }

    fun stored(ctx: Context): Stored {
        val j = Api.call(ctx, "GET", "/v1/me/stored")
        return Stored(
            j.optInt("name"), j.optInt("avatar"), j.optInt("group"), j.optInt("backup_days"),
            j.optInt("proposals"), j.optInt("points"), j.optInt("push"),
        )
    }

    /** "מחק את ימי הגלישה מהשרת": the backup goes, the phone stays as it is. */
    fun deleteBackup(ctx: Context) {
        Api.call(ctx, "DELETE", "/v1/backup")
        TransferPrefs(ctx).apply {
            sent = emptyMap()
            backedDays = 0
        }
    }

    /**
     * "מחק הכול" (spec 11; spec 10, rule 13): the phone is emptied at once and the server is asked to delete the
     * account. Without signal the request waits in [AccountPrefs] and goes at the next start that has signal
     * ([retry]). Map packs stay: they are nobody's. Returns true when the server already took the request.
     */
    fun deleteAccount(ctx: Context): Boolean {
        val app = ctx.applicationContext
        // never had signal: there is no account on the server to delete
        val sent = Api.account(app) == null || try {
            Api.call(app, "DELETE", "/v1/me")
            true
        } catch (_: Exception) {
            false
        }
        AccountPrefs(app).deletePending = !sent
        wipe(app)
        return sent
    }

    /** A deletion that could not be sent: sent now, quietly; it stays pending while there is no signal. */
    fun retry(ctx: Context) {
        val app = ctx.applicationContext
        val p = AccountPrefs(app)
        if (!p.deletePending) return
        if (Api.account(app) == null) {
            p.deletePending = false
            return
        }
        try {
            Api.call(app, "DELETE", "/v1/me")
            p.deletePending = false
        } catch (f: Api.Fail) {
            // the server no longer knows it: nothing is left to delete
            if (f.status == 401 || f.status == 404) p.deletePending = false
        } catch (_: Exception) {
        }
    }

    /** Everything of the person on the phone: recordings, processed days, settings and the backup bookkeeping. */
    private fun wipe(ctx: Context) {
        runCatching { RecordingService.stop(ctx) }
        PhoneDays(ctx).deleteAll()
        // the processed days of files that are gone are dropped by the next pass
        HistoryHub.store(ctx).refresh()
        Prefs(ctx).clearAll()
        TransferPrefs(ctx).clear()
        AppUnits.reset()
    }
}

/** What must outlive the deletion of the account on the phone: the request to the server that is still to go. */
class AccountPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("skiin.account", Context.MODE_PRIVATE)

    var deletePending: Boolean
        get() = sp.getBoolean("deletePending", false)
        set(v) = sp.edit().putBoolean("deletePending", v).apply()
}
