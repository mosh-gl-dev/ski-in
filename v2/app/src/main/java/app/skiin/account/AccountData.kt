package app.skiin.account

import app.skiin.planner.PlanSync
import app.skiin.transfer.HotelPoints
import app.skiin.work.WorkPlan
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.skiin.Prefs
import app.skiin.avatar.AvatarSync
import app.skiin.avatar.MyAvatar
import app.skiin.community.forgetAddDrafts
import app.skiin.group.GroupLine
import app.skiin.group.GroupRepo
import app.skiin.community.MyItemState
import app.skiin.community.MyItemsRepo
import app.skiin.core.handover.LostKeyRules
import app.skiin.history.HistorySites
import app.skiin.net.Api
import app.skiin.planner.PlannerStore
import app.skiin.rec.RecordingService
import app.skiin.settings.AppUnits
import app.skiin.settings.NoteSync
import app.skiin.transfer.PhoneDays
import app.skiin.transfer.TransferModel
import app.skiin.transfer.TransferPrefs
import app.skiin.ui.HistoryHub
import java.net.HttpURLConnection
import java.net.URL

/**
 * "מה שמור עליי בשרת" (spec 11): a count for each kind, as `GET /v1/me/stored` gives it, and in [more] the kinds
 * that answer does not have.
 */
data class Stored(
    val name: Int, val avatar: Int, val group: Int, val backupDays: Int, val proposals: Int, val points: Int, val push: Int,
    val more: StoredMore = StoredMore(),
    /** `terms` (1 or 0) and `plans` (a count) of the answer; null from a server that does not give them. */
    val terms: Int? = null,
    val plans: Int? = null,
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
            j.optInt("proposals"), j.optInt("points"), j.optInt("push"), more(ctx),
            terms = StoredRules.count(j.has("terms"), j.optInt("terms")),
            plans = StoredRules.count(j.has("plans"), j.optInt("plans")),
        )
    }

    /**
     * The kinds of spec 11 that `GET /v1/me/stored` does not count, from answers the server already gives
     * (`GET /v1/me`, `GET /v1/me/items`) and from the phone. Each on its own: one that fails leaves its row out
     * and the rest of the list stands.
     */
    private fun more(ctx: Context): StoredMore {
        val me = runCatching { Api.call(ctx, "GET", "/v1/me") }.getOrNull()
        // the list as "התרומות שלי" loads it: the server's answer, or the copy the phone kept of the last one
        val mine = runCatching { MyItemsRepo.load(ctx) }.getOrNull()
        val items = StoredRules.serverItems(
            mine?.items?.map { it.state == MyItemState.QUEUED },
            known = mine != null && (mine.problem == null || mine.copyAgeMs != null),
        )
        return StoredMore(
            items = items,
            hidden = me?.takeIf { it.has("hidden") }?.optBoolean("hidden"),
            walkie = me?.takeIf { it.has("walkie") }?.optBoolean("walkie"),
            notesOff = runCatching { NoteSync.offOnServer(ctx) }.getOrDefault(0),
            termsOnPhone = Prefs(ctx).privacyAcceptedMs > 0,
            plansOnPhone = runCatching { PlannerStore.saved(ctx).size }.getOrDefault(0),
        )
    }

    /**
     * "מחק את ימי הגלישה מהשרת": the backup goes, the phone stays as it is. The automatic backup is switched off
     * with it (the question says so): left on, the next daily backup would send every day up again without asking.
     */
    fun deleteBackup(ctx: Context) {
        Api.call(ctx, "DELETE", "/v1/backup")
        Prefs(ctx).autoBackup = false
        TransferPrefs(ctx).apply {
            deleteBackupPending = false
            sent = emptyMap()
            backedDays = 0
        }
    }

    /**
     * "מחק הכול" (spec 11; spec 10, rule 13): the phone is emptied at once and the server is asked to delete the
     * account. Without signal the request waits in [AccountPrefs], with the key of the account it is about, and goes
     * at the next start that has signal ([retry]). The phone forgets the key either way, so whatever the person does
     * next is a new account and the request that waits can never delete it ("גם אם המשתמש כבר התחיל חשבון חדש").
     * Map packs stay: they are nobody's. Returns true when the server already took the request.
     */
    @Synchronized
    fun deleteAccount(ctx: Context): Boolean {
        val app = ctx.applicationContext
        // the background jobs and the quiet backup stop before the key goes: none of them may make a new account
        runCatching { WorkPlan.cancelAll(app) }
        runCatching { PlanSync.reset(app) }
        val tried = current(app)
        // never had signal: there is no account on the server to delete
        val sent = tried == null || deleteOnServer(tried)
        // a call that ran beside the request may have made another account meanwhile: it goes as well
        val left = detach(app)
        val waiting = ArrayList<OldAccount>()
        if (!sent && tried != null) waiting.add(tried)
        if (left != null && left != tried) waiting.add(left)
        if (waiting.isNotEmpty()) AccountPrefs(app).apply { pending = pending + waiting }
        wipe(app)
        return sent
    }

    /** A deletion that could not be sent: sent now, quietly; it stays pending while there is no signal. */
    @Synchronized
    fun retry(ctx: Context) {
        val app = ctx.applicationContext
        val p = AccountPrefs(app)
        if (p.deletePending) {
            // a request kept by an earlier build, which left the key where the calls use it
            detach(app)?.let { p.pending = p.pending + it }
            p.deletePending = false
        }
        val waiting = p.pending
        if (waiting.isEmpty()) return
        val left = waiting.filterNot { deleteOnServer(it) }
        if (left.size != waiting.size) p.pending = left
    }

    /** The account the calls use now with the server it is on, or null before the first call made one. */
    private fun current(app: Context): OldAccount? {
        val sp = app.getSharedPreferences(NET_PREFS, Context.MODE_PRIVATE)
        val base = sp.getString("for", null)
        val token = sp.getString("token", null)
        return if (base.isNullOrBlank() || token.isNullOrBlank()) null else OldAccount(base, token)
    }

    /** The key the calls use now with the server it is on (the move between phones asks about it), or null. */
    fun key(ctx: Context): OldAccount? = current(ctx.applicationContext)

    /**
     * "העבר לטלפון הזה" (app.skiin.handover): the account that moved here takes the place net/Api.kt keeps the
     * account in, with the server the app talks to now. Under Api's own lock, as [detach]. Returns the account the
     * phone had until now, or null when it had none. A phone that was parked ([parked]) is not any more.
     */
    fun adopt(ctx: Context, account: String, token: String): OldAccount? = synchronized(Api) {
        val app = ctx.applicationContext
        val old = current(app)
        app.getSharedPreferences(NET_PREFS, Context.MODE_PRIVATE).edit()
            .putString("for", Api.base(app)).putString("account", account).putString("token", token).remove("parked").commit()
        old
    }

    /**
     * The account of the key [token] moved to another phone. When that key is this phone's, it leaves the phone (it
     * opens nothing any more) and the phone is parked in the same write: no call makes a new account by itself
     * ([Api.parked]). A phone with no key at all is parked as well. True when the phone holds no key now; false,
     * and nothing changed, when it holds another key (an account that moved in or was made meanwhile).
     */
    fun release(ctx: Context, token: String): Boolean = synchronized(Api) {
        val app = ctx.applicationContext
        val now = current(app)
        if (!LostKeyRules.leaves(removed = now?.token == token, hasKey = now != null)) return@synchronized false
        app.getSharedPreferences(NET_PREFS, Context.MODE_PRIVATE).edit()
            .remove("for").remove("token").remove("account").putString("parked", Api.base(app)).commit()
        true
    }

    /** The account of this phone moved to another phone and the person has not started a new one here ([Api.parked]). */
    fun parked(ctx: Context): Boolean = Api.parked(ctx.applicationContext)

    /**
     * "התחל חשבון חדש בטלפון הזה" on a phone whose account moved away: the next call makes a new, empty account,
     * as on a new install. Only an act of the person leads here.
     */
    fun startNew(ctx: Context) {
        synchronized(Api) {
            ctx.applicationContext.getSharedPreferences(NET_PREFS, Context.MODE_PRIVATE).edit().remove("parked").commit()
        }
    }

    /**
     * Takes the account out of the place net/Api.kt keeps it in ("skiin.net": for, token, account), so the next call
     * makes a new one. Under Api's own lock: its `token()` is synchronized on the object, and must not write a new
     * account between the read and the removal here.
     */
    private fun detach(app: Context): OldAccount? = synchronized(Api) {
        val old = current(app)
        // "מחק הכול" on a phone whose account moved away starts over as well: the mark of that goes with the key
        app.getSharedPreferences(NET_PREFS, Context.MODE_PRIVATE).edit()
            .remove("for").remove("token").remove("account").remove("parked").commit()
        old
    }

    /**
     * `DELETE /v1/me` with the key of [a] itself, not through [Api.call]: that one uses the phone's account of now,
     * and makes a new one when the server does not know the key. True when the account is gone from the server.
     */
    private fun deleteOnServer(a: OldAccount): Boolean {
        var c: HttpURLConnection? = null
        return try {
            c = URL(a.base + "/v1/me").openConnection() as HttpURLConnection
            c.requestMethod = "DELETE"
            // as net/Api.kt: Android's default names the phone model and build
            c.setRequestProperty("User-Agent", "SkiIn")
            c.setRequestProperty("Authorization", "Bearer " + a.token)
            c.connectTimeout = CONNECT_MS
            c.readTimeout = Api.READ_MS
            c.useCaches = false
            PendingDeletes.gone(c.responseCode)
        } catch (_: Exception) {
            false
        } finally {
            c?.disconnect()
        }
    }

    /**
     * Everything of the person on the phone: recordings, processed days, settings, the backup bookkeeping, and what
     * the other screens keep ([WipeList]). Each step on its own, so one that fails does not leave the rest behind.
     */
    private fun wipe(ctx: Context) {
        runCatching { RecordingService.stop(ctx) }
        // a flow that is running stops at its next day: it must not write days back beside the deletion
        runCatching { TransferModel.stop() }
        runCatching { PhoneDays(ctx).deleteAll() }
        // the processed days of files that are gone are dropped by the next pass
        runCatching { HistoryHub.store(ctx).refresh() }
        // Before the storage is emptied: the group's line and the profile's sync stop, and answers of theirs that are
        // still on their way are dropped from here on. Else one that lands after the clearing would write the erased
        // person's name back, into the phone and then to the new account.
        runCatching { GroupLine.stop() }
        runCatching { GroupRepo.reset() }
        runCatching { AvatarSync.reset() }
        runCatching { HotelPoints.reset() }
        runCatching { WipeList.files(ctx.filesDir, ctx.cacheDir) }
        runCatching { Prefs(ctx).clearAll() }
        // and again now that the storage is empty: a screen may have read the old name into the group's state in
        // between. Not posted to the main thread: it must be done before the first run composes.
        runCatching { GroupRepo.reset() }
        runCatching { TransferPrefs(ctx).clear() }
        // which sites the person skied at: its own file, and a copy in memory
        runCatching { HistorySites.clear(ctx) }
        for (name in WipeList.PREFS) runCatching { ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
        AppUnits.reset()
        // the name and the figure live on in memory as Compose state: emptied on the main thread, before the first
        // run shows again (the caller returns to the main thread after this was queued)
        Handler(Looper.getMainLooper()).post {
            runCatching { MyAvatar.reset() }
            // MyAvatar.save tells the group's state the name: emptied once more after the last writer of the name
            runCatching { GroupRepo.reset() }
            runCatching { forgetAddDrafts() }
        }
    }

    /** The settings file of net/Api.kt. */
    private const val NET_PREFS = "skiin.net"
    private const val CONNECT_MS = 10_000
}

/**
 * What must outlive the deletion of the account on the phone: the requests to the server that are still to go, each
 * with the key of the account it deletes. Written with commit: a request lost here is an account that stays.
 */
class AccountPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("skiin.account", Context.MODE_PRIVATE)

    /** Only read: an earlier build kept the request as a flag and left the key in "skiin.net" ([AccountData.retry]). */
    var deletePending: Boolean
        get() = sp.getBoolean("deletePending", false)
        set(v) {
            sp.edit().putBoolean("deletePending", v).commit()
        }

    var pending: List<OldAccount>
        get() = PendingDeletes.decode(sp.getString("pending", null))
        set(v) {
            sp.edit().putString("pending", PendingDeletes.encode(v)).commit()
        }
}
