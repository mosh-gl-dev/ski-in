package app.skiin.account

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.skiin.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "החשבון שלי" with the server behind it, asked again every time the screen opens. */
@Composable
fun AccountRoute(onBack: () -> Unit, onAvatar: () -> Unit, onSoon: (Int) -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf(AccountFacts()) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        facts = withContext(Dispatchers.IO) {
            try {
                val i = AccountData.info(ctx)
                facts.copy(loaded = true, offline = false, name = i.name, backupDays = i.backupDays)
            } catch (_: Exception) {
                facts.copy(loaded = false, offline = true)
            }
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
            toNew = { onSoon(R.string.acc_to_new) },
            fromOld = { onSoon(R.string.acc_from_old) },
            deleteBackup = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { AccountData.deleteBackup(ctx) }.isSuccess }
                    if (ok) facts = facts.copy(backupDays = 0) else tick++
                }
            },
            deleteAccount = onDelete,
        ),
    )
}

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
