package app.skiin.handover

import android.content.Context
import android.os.SystemClock
import app.skiin.BuildConfig
import app.skiin.Prefs
import app.skiin.account.AccountData
import app.skiin.account.AccountPrefs
import app.skiin.account.OldAccount
import app.skiin.avatar.AvatarSync
import app.skiin.avatar.MyAvatar
import app.skiin.core.avatar.Avatar
import app.skiin.core.handover.ClaimRules
import app.skiin.core.handover.ClaimStep
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.MoveLinkRules
import app.skiin.core.handover.MovedRules
import app.skiin.core.handover.MovedStep
import app.skiin.group.GroupLine
import app.skiin.group.GroupRepo
import app.skiin.net.Api
import app.skiin.net.ints
import app.skiin.settings.NoteSync
import app.skiin.transfer.TransferModel
import app.skiin.transfer.TransferPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/** A transfer code as the old phone shows it. [untilElapsed]: its end on this phone's own clock since boot. */
data class MoveTicket(val code: String, val uri: String, val untilElapsed: Long) {
    fun leftMs(): Long = untilElapsed - SystemClock.elapsedRealtime()
}

/** "נמצא החשבון של [שם]. N ימי גלישה": whose account a code is of. */
data class MoveFound(val name: String?, val days: Int)

/**
 * The account this phone holds itself, as the confirmation of a move tells it: the move puts another account in its
 * place. [name]: the display name, when the account has one. [empty]: nothing was ever kept in it ([AdoptRules.empty]).
 */
data class OwnAccount(
    val name: String?, val group: Boolean, val backupDays: Int, val proposals: Int, val points: Int, val empty: Boolean,
)

/** The settings file of the move: the watched key and the notices ([MovedAway]), the claim that waits, the link that waits. */
private fun moveSp(ctx: Context) = ctx.applicationContext.getSharedPreferences("skiin.move", Context.MODE_PRIVATE)

/**
 * A claim the new phone has sent or is about to send: the code, the secret it goes with, the backed-up days of the
 * account ([days], for the screen afterwards), and in [drop] the account this phone had that is deleted after the move.
 */
data class Claim(val code: String, val secret: String, val days: Int, val drop: OldAccount?)

/**
 * The claim that waits (v2/server/skiin/handover.py, "A lost answer"). The server gives the account's new key only in
 * the answer of the claim. If that answer is lost (no signal, the app closed) the key would exist nowhere, with the
 * code used up and the old phone cut off. So the phone makes a secret, writes it here before the call, and the server
 * gives a claim repeated with the same code and secret the same key again. Written with commit: a secret lost here is
 * an account nobody can open.
 */
internal object PendingClaim {
    fun get(ctx: Context): Claim? {
        val p = moveSp(ctx)
        val code = MoveCode.clean(p.getString("claimCode", null)) ?: return null
        val secret = p.getString("claimSecret", null)?.takeIf { ClaimRules.secretOk(it) } ?: return null
        val base = p.getString("claimDropBase", null)
        val token = p.getString("claimDropToken", null)
        val drop = if (base.isNullOrEmpty() || token.isNullOrEmpty()) null else OldAccount(base, token)
        return Claim(code, secret, p.getInt("claimDays", 0), drop)
    }

    /** A new claim of [code] with a new secret; it is on the disk when this returns. */
    fun start(ctx: Context, code: String, days: Int, drop: OldAccount?): Claim {
        val c = Claim(code, ClaimRules.secret(ByteArray(ClaimRules.SECRET_BYTES).also { SecureRandom().nextBytes(it) }), days, drop)
        val e = moveSp(ctx).edit().putString("claimCode", c.code).putString("claimSecret", c.secret).putInt("claimDays", days)
        if (drop != null) e.putString("claimDropBase", drop.base).putString("claimDropToken", drop.token)
        else e.remove("claimDropBase").remove("claimDropToken")
        if (!e.commit()) throw Api.Fail(500, "not_saved")
        return c
    }

    /** The claim [c] is over (the account is here, or the server said the code is not to be taken); a newer one stays. */
    fun clear(ctx: Context, c: Claim) {
        val p = moveSp(ctx)
        if (p.getString("claimSecret", null) != c.secret) return
        p.edit().remove("claimCode").remove("claimSecret").remove("claimDays").remove("claimDropBase").remove("claimDropToken").commit()
    }
}

/**
 * The calls of the move between phones (v2/server/README.md, `/v1/move/...`; server module skiin/handover.py).
 * Blocking calls that throw [Api.Fail]; run them off the main thread.
 */
object MoveNet {
    /**
     * The old phone: a new code of this phone's account; the one it had ends. The key the code was asked with is
     * remembered ([MovedAway]), so the phone can learn later that the account was taken with it.
     */
    fun newCode(ctx: Context): MoveTicket {
        val app = ctx.applicationContext
        val r = Api.call(app, "POST", "/v1/move/code", JSONObject())
        val code = MoveCode.clean(r.optString("code")) ?: throw Api.Fail(500, "bad_answer")
        // the server's clock is not the phone's: the time left counts from the answer, on a clock nobody can set
        val valid = r.optLong("valid_s", MoveCode.VALID_MS / 1000).coerceIn(1, 3600) * 1000
        AccountData.key(app)?.let { MovedAway.watch(app, it, System.currentTimeMillis() + valid) }
        return MoveTicket(code, r.optString("uri").ifEmpty { MoveCode.uri(code) }, SystemClock.elapsedRealtime() + valid)
    }

    /** The new phone: whose account the code is of. The code stays live. No key of this phone travels. */
    fun find(ctx: Context, code: String): MoveFound {
        val r = Api.anonymous(ctx.applicationContext, "POST", "/v1/move/find", JSONObject().put("code", code))
        return MoveFound(r.optString("name").takeIf { !r.isNull("name") && it.isNotBlank() }, r.optInt("days"))
    }

    /**
     * The new phone: takes the account. The code is used up. Returns the account's id and its new key. [secret]: made
     * and kept by this phone before the call ([PendingClaim]); the same code with the same secret gets the same
     * answer again, so a lost answer is asked for once more.
     */
    fun claim(ctx: Context, code: String, secret: String): Pair<String, String> {
        val body = JSONObject().put("code", code).put("secret", secret).put("lang", "he").put("app", BuildConfig.VERSION_NAME)
        val r = Api.anonymous(ctx.applicationContext, "POST", "/v1/move/claim", body)
        val account = r.optString("account")
        val token = r.optString("token")
        if (account.isEmpty() || token.isEmpty()) throw Api.Fail(500, "bad_answer")
        return account to token
    }

    /**
     * `GET /v1/move/state` with the key of [a] itself, not through [Api]: that one uses the phone's account of now.
     * True when the key was ended by a move, false when not, null when the server did not answer.
     */
    fun moved(a: OldAccount): Boolean? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(a.base + "/v1/move/state").openConnection() as HttpURLConnection
            c.requestMethod = "GET"
            // as net/Api.kt: Android's default names the phone model and build
            c.setRequestProperty("User-Agent", "SkiIn")
            c.setRequestProperty("Authorization", "Bearer " + a.token)
            c.connectTimeout = CONNECT_MS
            c.readTimeout = Api.READ_MS
            c.useCaches = false
            if (c.responseCode != 200) return null
            JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).takeIf { it.has("moved") }?.optBoolean("moved")
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    private const val CONNECT_MS = 10_000
}

/** Plain decisions of the move on the new phone, so a test can show them. */
object AdoptRules {
    /**
     * Is the account this phone had before the move an empty one: made by the app on its first call and never used
     * (the counts of `GET /v1/me/stored`). Only such an account is deleted after the move; nobody could reach it again.
     */
    fun empty(name: Int, avatar: Int, group: Int, backupDays: Int, proposals: Int, points: Int): Boolean =
        name == 0 && avatar == 0 && group == 0 && backupDays == 0 && proposals == 0 && points == 0

    /**
     * Whether the account the phone had is deleted on the server after the move: it is the one that was looked at
     * ([checked]) and may go ([empty]: nothing was kept in it, or the person agreed on the confirmation), it is still
     * the one that was replaced ([replaced]), and it is not the account that moved in.
     */
    fun dropsOld(checked: OldAccount?, replaced: OldAccount?, empty: Boolean, newToken: String): Boolean =
        empty && checked != null && checked == replaced && replaced.token != newToken
}

/**
 * "העבר לטלפון הזה" on the new phone (spec 11, "החשבון שלי": "אחרי העברה, בטלפון החדש: שם התצוגה, הדמות, חברות
 * הקבוצה ונקודות השותף מופיעים מיד"). The key goes where net/Api.kt keeps the account, and what the phone remembered
 * of the account it had (its group, its backup marks) is dropped, so "שחזור מגיבוי" and the next backup work with the
 * account that moved in. The ski days already on this phone stay and join that account's backup at the next backup
 * ("הם יתווספו לחשבון שעובר"). The settings stay as they are on this phone.
 *
 * The claim is kept on the phone from before it is sent until the key is stored ([PendingClaim]), so a claim whose
 * answer was lost is finished by the next try: the same button again, the screen opened again, or the next start
 * of the app ([resume]).
 */
object MoveIn {
    /** The code of the 409 of [take]: the phone's own account is not empty and the person did not say it may go. */
    const val OWN = "own_account"

    /** One take or resume at a time: two would both adopt and settle. */
    private val lock = Mutex()

    /** The code of a claim that still waits for its answer, or null. */
    fun waiting(ctx: Context): String? = PendingClaim.get(ctx)?.code

    /**
     * What the account this phone holds has in it, or null when the phone holds none (a new install, or a phone whose
     * account moved away): nothing is made for the question. Blocking; throws [Api.Fail] when the server did not say.
     */
    fun own(ctx: Context): OwnAccount? {
        val app = ctx.applicationContext
        if (Api.account(app) == null) return null
        val s = try {
            Api.call(app, "GET", "/v1/me/stored")
        } catch (f: Api.Fail) {
            if (f.status == 401 && f.code == Api.MOVED) return null
            throw f
        }
        val name = if (s.optInt("name") > 0) runCatching { Prefs(app).myName }.getOrDefault("").takeIf { it.isNotBlank() } else null
        return OwnAccount(
            name, s.optInt("group") > 0, s.optInt("backup_days"), s.optInt("proposals"), s.optInt("points"),
            AdoptRules.empty(s.optInt("name"), s.optInt("avatar"), s.optInt("group"), s.optInt("backup_days"), s.optInt("proposals"), s.optInt("points")),
        )
    }

    /**
     * Takes the account of [code]; returns the backed-up days of the account that is on the phone afterwards.
     * [dropOwn]: the person agreed that the account this phone holds is deleted from the server. An empty one is
     * deleted without asking; one that has something in it and no such word stops the move with 409 [OWN], before
     * anything was sent. Throws [Api.Fail]. When [waiting] still gives the code afterwards, the server did not answer
     * and the same call finishes the move later; otherwise nothing on the phone has changed.
     */
    suspend fun take(ctx: Context, code: String, days: Int, dropOwn: Boolean): Int = lock.withLock {
        // not cancellable: once the server gave the account to this phone, the phone must finish taking it
        withContext(NonCancellable + Dispatchers.IO) {
            val app = ctx.applicationContext
            val earlier = PendingClaim.get(app)
            if (earlier != null && earlier.code != code) {
                // A take of another code never got its answer. It may have moved that account already, so it is
                // settled first: if it did, that account is the one on this phone now and the screen says so.
                try {
                    return@withContext finish(app, earlier)
                } catch (f: Api.Fail) {
                    if (PendingClaim.get(app) != null) throw f
                }
            }
            val claim = PendingClaim.get(app)?.takeIf { it.code == code } ?: run {
                val mine = own(app)
                if (mine != null && !mine.empty && !dropOwn) throw Api.Fail(409, OWN)
                // read after the question: a call that found the key forgotten has made another account by now
                PendingClaim.start(app, code, days, AccountData.key(app).takeIf { mine != null })
            }
            finish(app, claim)
        }
    }

    /**
     * Finishes a claim that waits: sends it again and takes the account. Returns its backed-up days; null when no
     * claim waits. Throws [Api.Fail]: the claim still waits when there was no answer, and is over when the server
     * said the code cannot be taken ([waiting] tells which).
     */
    suspend fun resume(ctx: Context): Int? = lock.withLock {
        withContext(NonCancellable + Dispatchers.IO) {
            val app = ctx.applicationContext
            PendingClaim.get(app)?.let { finish(app, it) }
        }
    }

    /** "החשבון עבר לטלפון הזה" is still to be said: a move was finished at a start of the app, with no screen open. */
    fun notice(ctx: Context): Boolean = moveSp(ctx).getBoolean("arrived", false)

    fun seen(ctx: Context) {
        moveSp(ctx).edit().remove("arrived").commit()
    }

    /** At the start of the app: a claim that waits is finished, and the shell says that the account is here. */
    internal suspend fun atStart(ctx: Context) {
        if (waiting(ctx) == null) return
        val days = try {
            resume(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (days != null) {
            moveSp(ctx).edit().putBoolean("arrived", true).commit()
            MovedAway.changed()
        }
    }

    private suspend fun finish(app: Context, c: Claim): Int {
        val (account, token) = try {
            MoveNet.claim(app, c.code, c.secret)
        } catch (f: Api.Fail) {
            if (ClaimRules.after(f.status) == ClaimStep.DROP) PendingClaim.clear(app, c)
            throw f
        }
        val replaced = AccountData.adopt(app, account, token)
        // the key a code of this phone was shown with is not this phone's any more: nothing is asked about it
        runCatching { MovedAway.unwatch(app) }
        // In a claim that is repeated after the key was stored, the account "replaced" is the one that moved in; the
        // account to delete is then the one the claim itself remembers.
        val before = if (replaced?.token == token) c.drop else replaced
        val drop = c.drop
        if (drop != null && AdoptRules.dropsOld(drop, before, true, token)) {
            // written before the claim is let go: a deletion lost here is an account that stays with no key anywhere
            runCatching { AccountPrefs(app).apply { pending = pending + drop } }
        }
        settleLocal(app, account, c.days)
        PendingClaim.clear(app, c)
        // spec 11: "ימי הגלישה יורדים ברקע עם מד התקדמות, ב-Wi-Fi כברירת מחדל"; started here, so it goes on whatever
        // screen shows, and the account counts as identified for "שחזור מגיבוי"
        runCatching { TransferModel.afterMove(app, account) }
        // a QR link that still waits (it came in the first run) is of a code that is used by now, or of an account
        // this phone no longer looks for: it is not opened after the move
        runCatching { MoveLinkBox.forget(app) }
        runCatching { AccountData.retry(app) }
        settleNet(app)
        return c.days
    }

    /** What the phone remembered of the account it had. Nothing here waits for the server. */
    private fun settleLocal(app: Context, account: String, days: Int) {
        // the group of the account the phone had is not this account's
        runCatching { GroupRepo.reset() }
        runCatching {
            Prefs(app).apply {
                groupId = ""
                groupCache = ""
            }
        }
        runCatching { MyAvatar.accountIs(account) }
        // the event line of the account the phone had closes; whoever holds the line gets this account's
        runCatching { GroupLine.restart(app) }
        // the marks of what was backed up were about another account's backup: every day of this phone is new to this one
        runCatching {
            TransferPrefs(app).apply {
                sent = emptyMap()
                backedDays = days.coerceAtLeast(0)
                lastBackupMs = 0
                deleteBackupPending = false
                // a day deleted here under the account the phone had says nothing about this account's backup
                dropDeleted(deleted)
            }
        }
    }

    private suspend fun settleNet(app: Context) {
        // the name and the figure kept with the account are the ones to show; what this phone has fills what is missing
        try {
            val me = Api.call(app, "GET", "/v1/me")
            val p = Prefs(app)
            val serverName = if (me.isNull("name")) "" else me.optString("name")
            val server = Avatar.fromCodes(me.optJSONArray("avatar").ints())
            val serverMs = if (me.isNull("avatar_t")) 0L else me.optLong("avatar_t")
            val own = Avatar.decode(p.myAvatar)
            val name = serverName.ifEmpty { p.myName }
            when {
                server != null -> MyAvatar.adopt(app, name, server, serverMs)
                serverName.isNotEmpty() -> MyAvatar.adopt(app, name, own, p.myAvatarMs)
            }
            // what only this phone has (a figure, or a name the account lacks) goes up to the account
            if ((server == null && own != null) || (serverName.isEmpty() && name.isNotEmpty())) {
                p.profilePending = true
                AvatarSync.saved(app, offlineNote = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // no answer just now: the profile is asked for again like after a restore
            runCatching { AvatarSync.restored(app) }
        }
        try {
            GroupRepo.refresh(app)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // the group screen asks again when it opens
        }
        runCatching { NoteSync.changed(app) }
    }
}

/**
 * The old phone after the move (spec 11: "אחרי העברה, בטלפון הישן: בפתיחה הבאה מוצגת הודעה 'החשבון עבר לטלפון אחר'.
 * ימי הגלישה נשארים בו לצפייה; הוא אינו מקליט לחשבון, אינו בקבוצה ואינו שולח מיקום"). The phone learns that its key
 * was ended by a move in two ways: it remembers the key it showed a code with, in its own settings file, and asks
 * the server about that key ([check]) while the code shows and at the next starts until the answer is known; and any
 * call that gets 401 for the phone's key asks about it before anything else happens (net/Api.kt, [ended]). Either
 * way the phone then leaves the account and is parked: no call makes a new account by itself.
 */
object MovedAway {
    private fun sp(ctx: Context) = moveSp(ctx)

    private val ticks = MutableStateFlow(0)

    /** Counts up whenever a notice of the move was set: the shell reads [notice] and [MoveIn.notice] again. */
    val changes: StateFlow<Int> = ticks

    internal fun changed() {
        ticks.update { it + 1 }
    }

    /** How many screens say "החשבון עבר לטלפון אחר" themselves right now: while one does, no notice is kept for later. */
    val saying = AtomicInteger(0)

    /** A code was shown with the key [a]; it can be taken until [untilMs] (the phone's clock). */
    fun watch(ctx: Context, a: OldAccount, untilMs: Long) {
        sp(ctx).edit().putString("base", a.base).putString("token", a.token).putLong("until", untilMs).commit()
    }

    /** Whether a key is still being asked about: false means [check] would do nothing. */
    fun watching(ctx: Context): Boolean = !sp(ctx).getString("token", null).isNullOrEmpty()

    /** The watched key is not asked about any more: the phone took another account. */
    fun unwatch(ctx: Context) {
        synchronized(this) { sp(ctx).edit().remove("base").remove("token").remove("until").commit() }
    }

    /**
     * Asks the server whether the watched key was ended by a move. True when it was and the phone has left the
     * account by now ([leave]); the notice then waits to be shown ([notice]) unless a screen says it. Blocking; does
     * nothing without a watched key.
     */
    fun check(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val p = sp(app)
        val base = p.getString("base", null)
        val token = p.getString("token", null)
        if (base.isNullOrEmpty() || token.isNullOrEmpty()) return false
        // asked outside the lock: a slow answer must not hold up a call that waits to learn the same
        val answer = MoveNet.moved(OldAccount(base, token))
        return synchronized(this) {
            when (MovedRules.step(answer, System.currentTimeMillis(), p.getLong("until", 0))) {
                MovedStep.MOVED -> gone(app, token)
                MovedStep.FORGET -> {
                    if (p.getString("token", null) == token) p.edit().remove("base").remove("token").remove("until").commit()
                    false
                }
                MovedStep.KEEP_ASKING -> false
            }
        }
    }

    /**
     * For a call that got 401 with the key [token] of the server [base] (net/Api.kt): was the key ended by a move.
     * True when it was, and the phone has then left the account; false when not; null when the server did not answer.
     * Blocking.
     */
    fun ended(ctx: Context, base: String, token: String): Boolean? {
        val app = ctx.applicationContext
        // a call that was on its way when another one already learned it
        if (AccountData.parked(app) && AccountData.key(app) == null) return true
        val answer = MoveNet.moved(OldAccount(base, token))
        if (answer == true) synchronized(this) { gone(app, token) }
        return answer
    }

    /** The key [token] was ended by a move. True when the phone left the account; false when it holds another one. */
    private fun gone(app: Context, token: String): Boolean {
        val left = leave(app, token)
        val p = sp(app)
        val e = p.edit()
        if (p.getString("token", null) == token) e.remove("base").remove("token").remove("until")
        if (left && saying.get() == 0) e.putBoolean("notice", true)
        e.commit()
        changed()
        return left
    }

    /** "החשבון עבר לטלפון אחר" is still to be shown. */
    fun notice(ctx: Context): Boolean = sp(ctx).getBoolean("notice", false)

    /** The notice was shown and closed. */
    fun seen(ctx: Context) {
        sp(ctx).edit().remove("notice").commit()
    }

    /**
     * The phone lets go of the account that moved: its dead key, its group and its backup. The recordings, the
     * processed days, the name and the figure stay on the phone. The automatic backup is switched off, and the phone
     * is parked (AccountData.release), so nothing makes a new account for it and sends every day up again beside the
     * account that moved. Nothing of this happens, and false is returned, when the phone holds another key by now
     * (an account that moved in, or one made since): that account's group and backup are not the moved one's.
     */
    private fun leave(app: Context, token: String): Boolean {
        if (!runCatching { AccountData.release(app, token) }.getOrDefault(false)) return false
        runCatching { GroupLine.stop() }
        runCatching { GroupRepo.reset() }
        runCatching {
            Prefs(app).apply {
                groupId = ""
                groupCache = ""
                autoBackup = false
            }
        }
        runCatching { MyAvatar.accountIs(null) }
        runCatching {
            TransferPrefs(app).apply {
                sent = emptyMap()
                backedDays = 0
                deleteBackupPending = false
            }
        }
        return true
    }
}

/** What the move does once at every start of the app, before anything that talks to the server with the account. */
object MoveStart {
    /**
     * The old phone of a moved account learns it (spec 11: "בפתיחה הבאה מוצגת הודעה"), and a move to this phone whose
     * answer was lost is finished. Costs nothing on a phone that never showed or typed a code.
     */
    suspend fun run(ctx: Context) {
        val app = ctx.applicationContext
        if (MovedAway.watching(app)) runCatching { MovedAway.check(app) }
        MoveIn.atStart(app)
    }
}

/** The link of the QR that came while "העברה מטלפון ישן" could not open yet (the first run was not over). */
object MoveLinkBox {
    /** Keeps [code] with the time it came. */
    fun keep(ctx: Context, code: String, nowMs: Long = System.currentTimeMillis()) {
        moveSp(ctx).edit().putString("link", code).putLong("linkMs", nowMs).commit()
    }

    /** The code that waits, when it is still worth opening (a code lives 10 minutes); an older one is forgotten. */
    fun waiting(ctx: Context, nowMs: Long = System.currentTimeMillis()): String? {
        val p = moveSp(ctx)
        val code = MoveCode.clean(p.getString("link", null)) ?: return null
        if (MoveLinkRules.fresh(p.getLong("linkMs", 0), nowMs)) return code
        forget(ctx)
        return null
    }

    fun forget(ctx: Context) {
        moveSp(ctx).edit().remove("link").remove("linkMs").commit()
    }
}
