package app.skiin.handover

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.skiin.R
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.MoveProblem
import app.skiin.net.Api
import app.skiin.transfer.PhoneDays
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The link of the QR (`skiin://move?code=<8 digits>`) as Android hands it to the app. */
object MoveLinks {
    /**
     * Does this app open the link: true once the manifest has the intent filter of the scheme "skiin". Until then
     * the old phone shows no QR, since scanning it would lead nowhere.
     */
    @Suppress("DEPRECATION")
    fun opens(ctx: Context): Boolean = runCatching {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(MoveCode.uri("0".repeat(MoveCode.DIGITS)))).setPackage(ctx.packageName)
        ctx.packageManager.queryIntentActivities(view, 0).isNotEmpty()
    }.getOrDefault(false)

    /** The code of an intent that opened the app from the QR, or null for any other intent. */
    fun code(intent: Intent?): String? = if (intent?.action == Intent.ACTION_VIEW) MoveCode.fromUri(intent.dataString) else null
}

/** The code the old phone shows now: kept while the app lives, so a turn of the screen or a way out and back shows the same one. */
private object LiveTicket {
    @Volatile
    var ticket: MoveTicket? = null
}

private fun problemOf(e: Throwable?): MoveProblem = (e as? Api.Fail)?.let { MoveProblem.of(it.status, it.code) } ?: MoveProblem.OTHER

/**
 * "העברה לטלפון חדש" with the server behind it. A code is asked for when the screen opens (unless one still shows)
 * and on "קוד חדש". While it shows, the server is asked every few seconds whether the account was taken with it.
 */
@Composable
fun MoveOutRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var state by remember { mutableStateOf<MoveOut>(MoveOut.Loading) }
    var ask by remember { mutableStateOf(0) }
    val qr = remember { MoveLinks.opens(ctx) }
    BackHandler(onBack = onBack)
    LaunchedEffect(ask) {
        val shown = LiveTicket.ticket?.takeIf { ask == 0 && it.leftMs() > 0 }
        val t: MoveTicket
        if (shown != null) {
            t = shown
        } else {
            state = MoveOut.Loading
            val r = withContext(Dispatchers.IO) { runCatching { MoveNet.newCode(ctx) } }
            t = r.getOrNull() ?: run {
                state = MoveOut.Failed(problemOf(r.exceptionOrNull()))
                return@LaunchedEffect
            }
            LiveTicket.ticket = t
        }
        var gone = false
        val watcher = launch {
            while (isActive && !gone) {
                delay(POLL_MS)
                if (withContext(Dispatchers.IO) { MovedAway.check(ctx) }) gone = true
            }
        }
        while (!gone) {
            val left = t.leftMs()
            if (left <= 0) break
            state = MoveOut.Code(t.code, left, if (qr) t.uri else null)
            delay(TICK_MS)
        }
        watcher.cancel()
        // taken in its last seconds: asked once more before "הקוד פג"
        if (!gone) gone = withContext(Dispatchers.IO) { MovedAway.check(ctx) }
        LiveTicket.ticket = null
        if (gone) {
            // said here, on the screen: the notice of the next start is not needed any more
            MovedAway.seen(ctx)
            state = MoveOut.Moved
        } else {
            state = MoveOut.Expired
        }
    }
    MoveOutScreen(state, onNew = { ask++ }, onBack = onBack)
}

/**
 * "העברה מטלפון ישן" with the server behind it. [code]: digits that came with the link of the QR; the account they
 * are of is then asked for at once. [onRestore] opens "שחזור מגיבוי" after the move; null when the caller cannot.
 * [onBack] also closes the screen after the move.
 */
@Composable
fun MoveInRoute(onBack: () -> Unit, onRestore: (() -> Unit)? = null, code: String? = null) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf(MoveCode.typed(code.orEmpty())) }
    var step by remember { mutableStateOf<MoveInStep>(MoveInStep.Type()) }

    val find: () -> Unit = find@{
        val now = step
        if (now !is MoveInStep.Type || now.busy) return@find
        val c = MoveCode.clean(typed)
        if (c == null) {
            step = MoveInStep.Type(problem = MoveProblem.BAD_CODE)
            return@find
        }
        step = MoveInStep.Type(busy = true)
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { MoveNet.find(ctx, c) } }
            val found = r.getOrNull()
            step = if (found == null) {
                MoveInStep.Type(problem = problemOf(r.exceptionOrNull()))
            } else {
                // spec 11: "בטלפון הזה יש N ימי גלישה. הם יתווספו לחשבון שעובר"
                val own = withContext(Dispatchers.IO) { runCatching { PhoneDays(ctx).ski().size }.getOrDefault(0) }
                MoveInStep.Found(found.name, found.days, own)
            }
        }
    }
    val take: () -> Unit = take@{
        val now = step
        val c = MoveCode.clean(typed)
        if (now !is MoveInStep.Found || now.busy || c == null) return@take
        step = now.copy(busy = true)
        scope.launch {
            // not cancellable: once the server gave the account to this phone, the phone must finish taking it
            val r = withContext(NonCancellable + Dispatchers.IO) { runCatching { MoveIn.take(ctx, c, now.days) } }
            step = if (r.isSuccess) MoveInStep.Done(now.days) else MoveInStep.Type(problem = problemOf(r.exceptionOrNull()))
        }
    }
    // the system back: from the confirmation to the code; nothing while the server is asked or the account moves
    BackHandler {
        when (val now = step) {
            is MoveInStep.Found -> if (!now.busy) step = MoveInStep.Type()
            is MoveInStep.Type -> if (!now.busy) onBack()
            is MoveInStep.Done -> onBack()
        }
    }
    LaunchedEffect(Unit) {
        // opened from the QR: the code is whole already
        if (code != null && MoveCode.clean(typed) != null) find()
    }
    MoveInScreen(
        step, typed,
        MoveInActions(
            back = {
                when (val now = step) {
                    is MoveInStep.Found -> if (!now.busy) step = MoveInStep.Type()
                    is MoveInStep.Type -> if (!now.busy) onBack()
                    is MoveInStep.Done -> onBack()
                }
            },
            code = {
                typed = it
                // a problem said about the digits before is not about these
                (step as? MoveInStep.Type)?.let { s -> if (!s.busy && s.problem != null) step = MoveInStep.Type() }
            },
            find = find,
            take = take,
            cancel = { step = MoveInStep.Type() },
            restore = onRestore,
            close = onBack,
        ),
    )
}

/** "החשבון עבר לטלפון אחר", as a question over the screen with one answer. */
@Composable
fun MovedNoticeDialog(onClose: () -> Unit) {
    AskDialog(stringResource(R.string.mv_moved_title), stringResource(R.string.mv_ok), onClose, null, onClose) {
        DialogText(stringResource(R.string.mv_moved_text))
    }
}

/**
 * For the shell of the app (spec 11: "בפתיחה הבאה מוצגת הודעה 'החשבון עבר לטלפון אחר'"): when this phone showed a
 * transfer code, the server is asked once whether the account was taken with it, and the notice shows until closed.
 * Costs nothing on a phone that never showed a code.
 */
@Composable
fun MovedNotice() {
    val ctx = LocalContext.current.applicationContext
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        show = withContext(Dispatchers.IO) {
            if (MovedAway.watching(ctx)) runCatching { MovedAway.check(ctx) }
            MovedAway.notice(ctx)
        }
    }
    if (show) {
        MovedNoticeDialog {
            MovedAway.seen(ctx)
            show = false
        }
    }
}

private const val TICK_MS = 250L
private const val POLL_MS = 3_000L
