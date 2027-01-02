package app.skiin.account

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
import app.skiin.R
import app.skiin.handover.MoveInRoute
import app.skiin.handover.MoveOutRoute
import app.skiin.handover.MovedAway
import app.skiin.net.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "החשבון שלי" with the server behind it, asked again every time the screen opens. "העברה לטלפון חדש" and "העברה
 * מטלפון ישן" (app.skiin.handover) open inside this screen and close back to it; "אמצעי שחזור" (a phone number and an
 * SMS) is not built and goes to [onSoon]. [onRestore] opens "שחזור מגיבוי" after an account moved to this phone; null
 * when the caller has no way there, and then the screen says where the row is.
 *
 * On a phone whose account moved to another phone the server is not asked about the account at all (a call would
 * have to make a new one): the screen says "החשבון עבר לטלפון אחר" and offers "התחל חשבון חדש בטלפון הזה". The
 * notice itself is the shell's (handover.MovedNotice).
 */
@Composable
fun AccountRoute(
    onBack: () -> Unit, onAvatar: () -> Unit, onSoon: (Int) -> Unit, onDelete: () -> Unit, onRestore: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf(AccountFacts()) }
    var tick by remember { mutableStateOf(0) }
    // which of the two transfer screens is open over this one: SUB_NONE, SUB_TO_NEW or SUB_FROM_OLD
    var sub by rememberSaveable { mutableStateOf(SUB_NONE) }
    LaunchedEffect(tick) {
        facts = withContext(Dispatchers.IO) {
            // a phone that showed a transfer code learns here whether the account was taken with it
            runCatching { MovedAway.check(ctx) }
            val gone = facts.copy(loaded = false, offline = false, moved = true, name = null, backupDays = 0, stored = null)
            if (AccountData.parked(ctx)) {
                gone
            } else {
                try {
                    val i = AccountData.info(ctx)
                    facts.copy(loaded = true, offline = false, moved = false, name = i.name, backupDays = i.backupDays)
                } catch (f: Api.Fail) {
                    // this very call learned that the account moved: it made no new one
                    if (f.status == 401 && f.code == Api.MOVED) gone else facts.copy(loaded = false, offline = true, moved = false)
                } catch (_: Exception) {
                    facts.copy(loaded = false, offline = true, moved = false)
                }
            }
        }
    }
    when (sub) {
        SUB_TO_NEW -> {
            MoveOutRoute(onBack = {
                sub = SUB_NONE
                tick++
            })
            return
        }
        SUB_FROM_OLD -> {
            MoveInRoute(
                onBack = {
                    sub = SUB_NONE
                    tick++
                },
                onRestore = onRestore?.let { go ->
                    {
                        sub = SUB_NONE
                        tick++
                        go()
                    }
                },
            )
            return
        }
    }
    AccountScreen(
        facts,
        AccountActions(
            back = onBack,
            avatar = onAvatar,
            stored = {
                scope.launch {
                    val s = withContext(Dispatchers.IO) { runCatching { AccountData.stored(ctx) }.getOrNull() }
                    facts = if (s == null) facts.copy(offline = true) else facts.copy(stored = s)
                }
            },
            closeStored = { facts = facts.copy(stored = null) },
            recovery = { onSoon(R.string.acc_recovery) },
            toNew = { sub = SUB_TO_NEW },
            fromOld = { sub = SUB_FROM_OLD },
            deleteBackup = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { AccountData.deleteBackup(ctx) }.isSuccess }
                    if (ok) facts = facts.copy(backupDays = 0) else tick++
                }
            },
            deleteAccount = onDelete,
            startNew = {
                scope.launch {
                    // the person's own word: the next call makes a new, empty account for this phone
                    withContext(Dispatchers.IO) { runCatching { app.skiin.group.StartNew.go(ctx) } }
                    tick++
                }
            },
        ),
    )
}

private const val SUB_NONE = 0
private const val SUB_TO_NEW = 1
private const val SUB_FROM_OLD = 2

/**
 * The confirmation of "מחיקת החשבון והנתונים". [onDone] runs after the phone was emptied: the app starts again at
 * "מה האפליקציה עושה", as after a new install. [partner]: the person is a registered partner (spec 10: the
 * registration was approved), which adds the line about the points; false until the shell has that status to give.
 */
@Composable
fun AccountDeleteRoute(onExport: () -> Unit, onDone: () -> Unit, onCancel: () -> Unit, partner: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    // the deletion cannot be taken back once it began: the system back waits for it too (the screen's own "בטל",
    // arrow and export do the same), so the person is never left in the app believing it was cancelled
    BackHandler(enabled = working) {}
    AccountDeleteScreen(
        working, onExport,
        onDelete = {
            if (!working) {
                working = true
                scope.launch {
                    try {
                        // not cancellable: once it began, the phone is emptied whatever happens to the screen
                        withContext(NonCancellable + Dispatchers.IO) { runCatching { AccountData.deleteAccount(ctx) } }
                    } finally {
                        // always: the app must not stay open on data that is gone
                        onDone()
                    }
                }
            }
        },
        onCancel = onCancel,
        partner = partner,
    )
}
