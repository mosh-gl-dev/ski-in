package app.skiin.handover

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.account.AccountData
import app.skiin.core.handover.MoveCode
import app.skiin.net.Api
import app.skiin.transfer.TransferModel
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import kotlinx.coroutines.Dispatchers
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

/**
 * The code the old phone shows now, and how the last one ended: kept while the app lives, so a turn of the screen or
 * a way out and back shows the same thing. Without [ended], a turn on "הקוד פג" asked for a new code by itself.
 */
private object LiveTicket {
    @Volatile
    var ticket: MoveTicket? = null

    /** [MoveOut.Expired] or [MoveOut.Failed] of the last code; null while a code shows or before the first. */
    @Volatile
    var ended: MoveOut? = null
}

private fun movedAway(e: Throwable?): Boolean = e is Api.Fail && e.status == 401 && e.code == Api.MOVED

/**
 * "העברה לטלפון חדש" with the server behind it. A code is asked for when the screen is opened (unless one still
 * shows) and on "קוד חדש", never because the screen was built again. While it shows, the server is asked every few
 * seconds whether the account was taken with it. A phone whose account already moved shows that, and asks for nothing.
 */
@Composable
fun MoveOutRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var state by remember { mutableStateOf<MoveOut>(MoveOut.Loading) }
    // counts the taps on "קוד חדש" on this build of the screen only: after a turn it is 0 and nothing is asked for
    var ask by remember { mutableStateOf(0) }
    // false on the first build of a visit, true after a turn of the screen
    var entered by rememberSaveable { mutableStateOf(false) }
    val qr = remember { MoveLinks.opens(ctx) }
    BackHandler(onBack = onBack)
    // "החשבון עבר לטלפון אחר" is said by this screen itself: no notice is kept for the shell meanwhile
    DisposableEffect(Unit) {
        MovedAway.saying.incrementAndGet()
        onDispose { MovedAway.saying.decrementAndGet() }
    }
    LaunchedEffect(ask) {
        if (!entered || ask > 0) LiveTicket.ended = null
        entered = true
        if (withContext(Dispatchers.IO) { AccountData.parked(ctx) }) {
            LiveTicket.ticket = null
            state = MoveOut.Moved
            return@LaunchedEffect
        }
        LiveTicket.ended?.let {
            state = it
            return@LaunchedEffect
        }
        val shown = LiveTicket.ticket?.takeIf { ask == 0 && it.leftMs() > 0 }
        val t: MoveTicket
        if (shown != null) {
            t = shown
        } else {
            state = MoveOut.Loading
            val r = withContext(Dispatchers.IO) { runCatching { MoveNet.newCode(ctx) } }
            t = r.getOrNull() ?: run {
                val e = r.exceptionOrNull()
                // the account was taken with the code that showed until now: said, and no account is made to get a code for
                state = if (movedAway(e)) MoveOut.Moved else MoveOut.Failed(problemOf(e)).also { LiveTicket.ended = it }
                return@LaunchedEffect
            }
            LiveTicket.ticket = t
        }
        var gone = false
        val watcher = launch {
            while (isActive && !gone) {
                delay(POLL_MS)
                // the watched key, or any call of the app that learned it meanwhile
                if (withContext(Dispatchers.IO) { MovedAway.check(ctx) || AccountData.parked(ctx) }) gone = true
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
        if (!gone) gone = withContext(Dispatchers.IO) { MovedAway.check(ctx) || AccountData.parked(ctx) }
        LiveTicket.ticket = null
        if (gone) {
            // said here, on the screen: the notice of the next start is not needed any more
            MovedAway.seen(ctx)
            state = MoveOut.Moved
        } else {
            LiveTicket.ended = MoveOut.Expired
            state = MoveOut.Expired
        }
    }
    MoveOutScreen(state, onNew = { ask++ }, onBack = onBack)
}

/**
 * "העברה מטלפון ישן" with the server behind it. Where the flow stands is kept by [MoveInFlow], not here, so the
 * screen built again (the phone turned) shows the same step and asks the server nothing. [code]: digits that came
 * with the link of the QR; the account they are of is asked for once, when the screen is opened. [onRestore] opens
 * "שחזור מגיבוי" after the move; null when the caller cannot. [onBack] also closes the screen after the move,
 * unless [onDone] is given: then that closes it once the account is here (the first run goes on from there).
 */
@Composable
fun MoveInRoute(onBack: () -> Unit, onRestore: (() -> Unit)? = null, code: String? = null, onDone: (() -> Unit)? = null) {
    val ctx = LocalContext.current.applicationContext
    val step by MoveInFlow.step.collectAsStateWithLifecycle()
    val typed by MoveInFlow.typed.collectAsStateWithLifecycle()
    // false on the first build of a visit, true after a turn of the screen
    var entered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!entered) {
            entered = true
            MoveInFlow.enter(ctx, code)
        }
    }
    // the restore that a move starts asks about mobile data only while this screen shows
    DisposableEffect(Unit) {
        TransferModel.moveScreen(shown = true)
        onDispose { TransferModel.moveScreen(shown = false) }
    }
    val close: () -> Unit = {
        val moved = MoveInFlow.step.value is MoveInStep.Done
        MoveInFlow.leave()
        // "להוריד בסלולר?" that was not answered here is not left for another screen: the days wait for Wi-Fi
        TransferModel.moveClosed()
        if (moved && onDone != null) onDone() else onBack()
    }
    // back: from the confirmation to the code; nothing while the server is asked or the account moves
    val back: () -> Unit = {
        when (val now = step) {
            is MoveInStep.Found -> MoveInFlow.cancel()
            is MoveInStep.Type -> if (!now.busy) close()
            is MoveInStep.Done -> close()
            MoveInStep.Resuming -> Unit
        }
    }
    BackHandler(onBack = back)
    MoveInScreen(
        step, typed,
        MoveInActions(
            back = back,
            code = { MoveInFlow.type(it) },
            find = { MoveInFlow.find(ctx) },
            take = { MoveInFlow.take(ctx) },
            cancel = { MoveInFlow.cancel() },
            restore = onRestore?.let { go ->
                {
                    MoveInFlow.leave()
                    go()
                }
            },
            close = close,
        ),
        // the ski days started to come down with the move: how far they are
        restoreLine = { app.skiin.transfer.RestoreLine() },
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
 * For the shell of the app. On the old phone (spec 11: "בפתיחה הבאה מוצגת הודעה 'החשבון עבר לטלפון אחר'"): the notice
 * shows until closed, at the start and also the moment a call learns that the account moved. On the new phone: a move
 * whose answer was lost and that the start of the app finished says "החשבון עבר לטלפון הזה". The asking itself is
 * [MoveStart.run], which the shell runs before anything else talks to the server. Costs nothing on a phone that
 * never showed or typed a code.
 */
@Composable
fun MovedNotice() {
    val ctx = LocalContext.current.applicationContext
    val tick by MovedAway.changes.collectAsStateWithLifecycle()
    var away by remember { mutableStateOf(false) }
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        val (a, h) = withContext(Dispatchers.IO) { MovedAway.notice(ctx) to MoveIn.notice(ctx) }
        away = a
        here = h
    }
    if (away) {
        MovedNoticeDialog {
            MovedAway.seen(ctx)
            away = false
        }
    } else if (here) {
        val close: () -> Unit = {
            MoveIn.seen(ctx)
            here = false
        }
        AskDialog(
            title = stringResource(R.string.mv_done_title), confirm = stringResource(R.string.mv_ok), onConfirm = close,
            dismiss = null, onDismiss = close,
        ) {
            DialogText(stringResource(R.string.mv_done_text))
            DialogText(stringResource(R.string.mv_done_restore_hint), dim = true)
        }
    }
}

private const val TICK_MS = 250L
private const val POLL_MS = 3_000L
