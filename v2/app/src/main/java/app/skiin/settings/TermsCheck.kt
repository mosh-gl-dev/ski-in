package app.skiin.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.net.Api
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One section of the terms document: its heading and its paragraph. */
data class TermsSection(val h: String, val p: String)

/**
 * A terms document that came from the server (`GET /v1/terms`, v2/server/skiin/termsdoc.py): its [version], the
 * last version that changed what the user agreed to ([material]), its date and its text.
 */
data class TermsDocument(val version: Int, val material: Int, val updated: String, val sections: List<TermsSection>)

/** What the phone knows of the terms now: the document it holds beside the packed one, and whether to ask. */
data class TermsNow(val kept: TermsDocument?, val asks: Boolean)

/** The newer terms document and the "עדכנו את התנאים" question (spec 11), apart from the phone, for the tests. */
object TermsDocRules {
    /** "At most once a day": how long after an answer of the server the next question goes. Not in the spec. */
    const val CHECK_EVERY_MS = 24L * 3600_000

    /** A question that got no answer (no signal) is not asked again before this. Not in the spec. */
    const val RETRY_MS = 3600_000L

    /** The limits of v2/server/skiin/termsdoc.py: a document outside them is not kept. */
    const val MAX_VERSION = 1_000_000
    const val MAX_SECTIONS = 40
    const val MAX_HEADING = 200
    const val MAX_PARAGRAPH = 20_000

    /** In a paragraph of a server document: the recording range, written in the phone's units. */
    const val KM = "{km}"

    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

    /**
     * Is the server asked now. Never before the privacy screen was confirmed ([acceptedMs] 0): until then the app
     * sends nothing. [okMs] is the last answer, [tryMs] the last question; a clock set back asks again.
     */
    fun due(nowMs: Long, acceptedMs: Long, okMs: Long, tryMs: Long): Boolean {
        if (acceptedMs <= 0) return false
        if (okMs > 0 && nowMs >= okMs && nowMs - okMs < CHECK_EVERY_MS) return false
        return !(tryMs > 0 && nowMs >= tryMs && nowMs - tryMs < RETRY_MS)
    }

    /** [doc] when it is one the phone may show, else null. */
    fun valid(doc: TermsDocument): TermsDocument? {
        if (doc.version !in 1..MAX_VERSION || doc.material !in 1..doc.version) return null
        if (!DATE.matches(doc.updated) || doc.sections.size !in 1..MAX_SECTIONS) return null
        val ok = doc.sections.all { it.h.isNotBlank() && it.h.length <= MAX_HEADING && it.p.isNotBlank() && it.p.length <= MAX_PARAGRAPH }
        return if (ok) doc else null
    }

    /** The version the phone holds: the packed one, or the [kept] one when it is newer. */
    fun inForce(packed: Int, kept: TermsDocument?): Int = maxOf(packed, kept?.version ?: 0)

    /** The document the terms screen shows from the server's text: [kept] when it is newer than the packed one. */
    fun shown(packed: Int, kept: TermsDocument?): TermsDocument? = kept?.takeIf { it.version > packed }

    /** Does a document the server sent replace what the phone holds: only a valid one that is newer. */
    fun replaces(packed: Int, kept: TermsDocument?, sent: TermsDocument?): Boolean =
        sent != null && valid(sent) != null && sent.version > inForce(packed, kept)

    /**
     * Spec 11: "מסמך התנאים השתנה מהותית: בפתיחה הבאה של האפליקציה מוצגת חלונית 'עדכנו את התנאים'". The user
     * confirmed the privacy screen with version [accepted]; the document the phone holds now changed materially
     * after it. [packedMaterial] is the last material change of the packed text, [serverMaterial] the one the
     * server named (0 when it never answered); neither counts beyond the version the phone can show.
     */
    fun asks(acceptedMs: Long, accepted: Int, packed: Int, packedMaterial: Int, kept: TermsDocument?, serverMaterial: Int): Boolean {
        if (acceptedMs <= 0) return false
        val have = inForce(packed, kept)
        val material = maxOf(packedMaterial, kept?.material ?: 0, serverMaterial).coerceAtMost(have)
        return material > accepted
    }

    /** A paragraph as it is shown: [KM] becomes the range [km] ("100 ק״מ", or "62 מייל (100 ק״מ)"). */
    fun text(p: String, km: String): String = p.replace(KM, km)
}

/**
 * The terms document beside the packed one (spec 11: "כשיש קליטה ויש גרסה חדשה יותר בשרת, היא מוחלפת ותאריך העדכון
 * משתנה"; spec 02: "נשמר במטמון עד שמגיעה גרסה חדשה"). The server is asked quietly, at most once a day, with a call
 * that carries no account and makes none. The document is public text: it is kept in a file of the app and is not
 * part of what "מחק הכול" erases.
 */
object TermsCheck {
    private const val SP = "skiin.terms.doc"
    private const val FILE = "terms-doc.json"
    private const val OK_MS = "okMs"
    private const val TRY_MS = "tryMs"
    private const val MATERIAL = "material"

    private val flow = MutableStateFlow(TermsNow(null, false))

    /** What the terms screen and the question show. Filled by [load]. */
    val now: StateFlow<TermsNow> = flow

    @Volatile
    private var loaded = false
    private var kept: TermsDocument? = null

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE)

    /** The version of the document the phone holds, for the consent that is saved with it. Reads a small file once. */
    fun inForce(ctx: Context): Int = TermsDocRules.inForce(Rules.TERMS_VERSION, load(ctx))

    /** The kept document, read once a process. Blocking on its first call. */
    @Synchronized
    fun load(ctx: Context): TermsDocument? {
        if (!loaded) {
            kept = runCatching { file(ctx).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.let { parse(JSONObject(it)) } }.getOrNull()
                ?.let { TermsDocRules.valid(it) }
            loaded = true
            publish(ctx)
        }
        return kept
    }

    /**
     * Once at the start of the app, off the main thread: asks the server when it is due and keeps a newer document.
     * Without signal nothing changes. Never makes an account: the call is anonymous.
     */
    fun refresh(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = ctx.applicationContext
        val have = load(app)
        val s = sp(app)
        if (!TermsDocRules.due(nowMs, Prefs(app).privacyAcceptedMs, s.getLong(OK_MS, 0), s.getLong(TRY_MS, 0))) return
        s.edit().putLong(TRY_MS, nowMs).apply()
        val packed = Rules.TERMS_VERSION
        val answer = try {
            Api.anonymous(app, "GET", "/v1/terms?have=" + TermsDocRules.inForce(packed, have))
        } catch (e: Exception) {
            return
        }
        val sent = runCatching { parse(answer) }.getOrNull()
        if (TermsDocRules.replaces(packed, have, sent) && sent != null) {
            val ok = runCatching {
                val tmp = File(app.filesDir, "$FILE.tmp")
                tmp.writeText(json(sent).toString(), Charsets.UTF_8)
                if (!tmp.renameTo(file(app))) {
                    file(app).delete()
                    check(tmp.renameTo(file(app)))
                }
            }.isSuccess
            if (!ok) return                                    // no room: asked again in an hour
            synchronized(this) { kept = sent }
        }
        s.edit().putLong(OK_MS, nowMs).putInt(MATERIAL, answer.optInt("material", 0).coerceIn(0, TermsDocRules.MAX_VERSION)).apply()
        publish(app)
    }

    /**
     * "הבנתי": the version the phone holds is the accepted one from now. [app.skiin.account.TermsSync] hears the
     * change and sends it to the account, when there is one.
     */
    fun accept(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        if (prefs.privacyAcceptedMs <= 0) return               // the first consent is the privacy screen's, not this
        prefs.privacyAcceptedMs = nowMs
        prefs.privacyTermsVersion = inForce(app)
        publish(app)
    }

    private fun publish(ctx: Context) {
        val prefs = Prefs(ctx)
        val doc = synchronized(this) { kept }
        val asks = TermsDocRules.asks(
            prefs.privacyAcceptedMs, prefs.privacyTermsVersion, Rules.TERMS_VERSION, TermsRules.MATERIAL, doc, sp(ctx).getInt(MATERIAL, 0),
        )
        flow.value = TermsNow(TermsDocRules.shown(Rules.TERMS_VERSION, doc), asks)
    }

    /** The document of an answer or of the kept file; null when it carries no text. */
    private fun parse(j: JSONObject): TermsDocument? {
        val a = j.optJSONArray("sections") ?: return null
        val sections = (0 until a.length()).map { i ->
            val o = a.optJSONObject(i) ?: return null
            TermsSection(o.optString("h"), o.optString("p"))
        }
        return TermsDocument(j.optInt("version", 0), j.optInt("material", 0), j.optString("updated"), sections)
    }

    private fun json(d: TermsDocument): JSONObject = JSONObject().put("version", d.version).put("material", d.material)
        .put("updated", d.updated)
        .put("sections", JSONArray().also { a -> d.sections.forEach { a.put(JSONObject().put("h", it.h).put("p", it.p)) } })
}

/**
 * For the shell of the app, once the first run is over ([onboardDone]): the quiet daily question to the server, and
 * spec 11's "עדכנו את התנאים" with "קרא" and "הבנתי". "הבנתי" saves the new version as accepted. "קרא" opens the
 * document ([onRead]), which carries its own "הבנתי" while the change waits. Closed any other way, the question
 * comes back at the next opening of the app.
 */
@Composable
fun TermsUpdateNotice(onboardDone: Boolean, onRead: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val now by TermsCheck.now.collectAsStateWithLifecycle()
    // closed for this opening of the app ("קרא", back): kept through a turn of the phone, not through a new start
    var closed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(onboardDone) {
        if (onboardDone) withContext(Dispatchers.IO) { runCatching { TermsCheck.refresh(ctx) } }
    }
    if (!onboardDone || !now.asks || closed) return
    AskDialog(
        title = stringResource(R.string.w9_terms_new_title), confirm = stringResource(R.string.w9_terms_new_ok),
        onConfirm = { TermsCheck.accept(ctx) },
        dismiss = stringResource(R.string.w9_terms_new_read),
        onDismiss = {
            closed = true
            onRead()
        },
        onOutside = { closed = true },
    ) { DialogText(stringResource(R.string.w9_terms_new_text)) }
}
