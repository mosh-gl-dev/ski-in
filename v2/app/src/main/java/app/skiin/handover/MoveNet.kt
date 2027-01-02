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
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.MovedRules
import app.skiin.core.handover.MovedStep
import app.skiin.group.GroupLine
import app.skiin.group.GroupRepo
import app.skiin.net.Api
import app.skiin.net.ints
import app.skiin.settings.NoteSync
import app.skiin.transfer.TransferPrefs
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A transfer code as the old phone shows it. [untilElapsed]: its end on this phone's own clock since boot. */
data class MoveTicket(val code: String, val uri: String, val untilElapsed: Long) {
    fun leftMs(): Long = untilElapsed - SystemClock.elapsedRealtime()
}

/** "נמצא החשבון של [שם]. N ימי גלישה": whose account a code is of. */
data class MoveFound(val name: String?, val days: Int)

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

    /** The new phone: takes the account. The code is used up. Returns the account's id and its new key. */
    fun claim(ctx: Context, code: String): Pair<String, String> {
        val body = JSONObject().put("code", code).put("lang", "he").put("app", BuildConfig.VERSION_NAME)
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
     * Whether the account the phone had is deleted on the server after the move: it is the one that was found empty
     * ([checked]), it is still the one that was replaced ([replaced]), and it is not the account that moved in.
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
 */
object MoveIn {
    /** Throws [Api.Fail] when the server refuses the code; after that nothing on the phone has changed. */
    suspend fun take(ctx: Context, code: String, days: Int) {
        val app = ctx.applicationContext
        // the account the app made for this phone by itself, when nothing was ever kept in it, is deleted afterwards
        val empty = Api.account(app) != null && runCatching {
            val s = Api.call(app, "GET", "/v1/me/stored")
            AdoptRules.empty(s.optInt("name"), s.optInt("avatar"), s.optInt("group"), s.optInt("backup_days"), s.optInt("proposals"), s.optInt("points"))
        }.getOrDefault(false)
        val checked = AccountData.key(app)
        val (account, token) = MoveNet.claim(app, code)
        val replaced = AccountData.adopt(app, account, token)
        settle(app, account, days)
        if (AdoptRules.dropsOld(checked, replaced, empty, token) && replaced != null) {
            runCatching {
                AccountPrefs(app).apply { pending = pending + replaced }
                AccountData.retry(app)
            }
        }
    }

    private suspend fun settle(app: Context, account: String, days: Int) {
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
 * ימי הגלישה נשארים בו לצפייה; הוא אינו מקליט לחשבון, אינו בקבוצה ואינו שולח מיקום"). The phone remembers the key it
 * showed a code with, in its own settings file, and asks the server about that key ([check]): while the code shows,
 * and at the next starts until the answer is known.
 */
object MovedAway {
    private const val SP = "skiin.move"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    /** A code was shown with the key [a]; it can be taken until [untilMs] (the phone's clock). */
    fun watch(ctx: Context, a: OldAccount, untilMs: Long) {
        sp(ctx).edit().putString("base", a.base).putString("token", a.token).putLong("until", untilMs).commit()
    }

    /** Whether a key is still being asked about: false means [check] would do nothing. */
    fun watching(ctx: Context): Boolean = !sp(ctx).getString("token", null).isNullOrEmpty()

    /**
     * Asks the server whether the watched key was ended by a move. True when it was, now: the phone has then left
     * the account ([leave]) and the notice waits to be shown ([notice]). Blocking; does nothing without a watched key.
     */
    @Synchronized
    fun check(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val p = sp(app)
        val base = p.getString("base", null)
        val token = p.getString("token", null)
        if (base.isNullOrEmpty() || token.isNullOrEmpty()) return false
        return when (MovedRules.step(MoveNet.moved(OldAccount(base, token)), System.currentTimeMillis(), p.getLong("until", 0))) {
            MovedStep.MOVED -> {
                leave(app, token)
                p.edit().remove("base").remove("token").remove("until").putBoolean("notice", true).commit()
                true
            }
            MovedStep.FORGET -> {
                p.edit().remove("base").remove("token").remove("until").commit()
                false
            }
            MovedStep.KEEP_ASKING -> false
        }
    }

    /** "החשבון עבר לטלפון אחר" is still to be shown. */
    fun notice(ctx: Context): Boolean = sp(ctx).getBoolean("notice", false)

    /** The notice was shown and closed. */
    fun seen(ctx: Context) {
        sp(ctx).edit().remove("notice").commit()
    }

    /**
     * The phone lets go of the account that moved: its dead key, its group and its backup. The recordings, the
     * processed days, the name and the figure stay on the phone. The automatic backup is switched off: left on, the
     * next backup would make a new account for this phone and send every day up again, beside the account that moved.
     */
    private fun leave(app: Context, token: String) {
        runCatching { GroupLine.stop() }
        runCatching { AccountData.dropKey(app, token) }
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
    }
}
