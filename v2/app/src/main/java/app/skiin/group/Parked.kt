package app.skiin.group

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.skiin.Prefs
import app.skiin.R
import app.skiin.account.AccountData
import app.skiin.avatar.AvatarSync
import app.skiin.net.Api
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a loop that keeps a line to the server open does after a failure. */
enum class LineStep {
    /** The account of this phone moved to another phone: the loop ends. Only an act of the person starts it again. */
    STOP,
    /** No answer: the state is marked offline, and the loop tries again after its wait. */
    RETRY_OFFLINE,
    /** A refusal or another failure: tried again after the wait, and nothing is said. */
    RETRY,
}

/**
 * The plain rules of a phone whose account moved to another phone ("parked": it holds no key, and no call makes a
 * new account by itself; each fails with 401 `moved`, net/Api.kt). Spec 11, "החשבון שלי": on the old phone a new
 * account starts only by "התחל חשבון חדש בטלפון הזה".
 */
object ParkedRules {
    /** The failure every call gets on such a phone. */
    fun moved(status: Int, code: String): Boolean = status == 401 && code == Api.MOVED

    /**
     * After a failure of the group's line. [status] and [code]: of the server's refusal, null for any other failure;
     * 0 is "no answer". A phone whose account moved gets the same failure at once, without the network, however
     * often it asks: the loop stops instead of going round.
     */
    fun afterFail(status: Int?, code: String?): LineStep = when {
        // a failure that is not a refusal of the server counts as "no answer", as before
        status == null -> LineStep.RETRY_OFFLINE
        moved(status, code.orEmpty()) -> LineStep.STOP
        status == 0 -> LineStep.RETRY_OFFLINE
        else -> LineStep.RETRY
    }

    /**
     * Whether an action that needs the account (a new group, a join, the backup switched on) asks "התחל חשבון חדש
     * בטלפון הזה" first: only on a phone whose account moved away. On any other phone the action just runs.
     */
    fun asksFirst(parked: Boolean): Boolean = parked
}

/** "התחל חשבון חדש בטלפון הזה", said by the person: what follows it on the phone. */
object StartNew {
    /**
     * The phone may make an account again (AccountData.startNew); the next call makes a new, empty one. The name
     * and the figure kept on the phone go up to it, so the members of a group made next see them, and the group's
     * line starts again for whoever holds it. Blocking (storage only).
     */
    fun go(ctx: Context) {
        val app = ctx.applicationContext
        AccountData.startNew(app)
        runCatching {
            val p = Prefs(app)
            if (p.myName.isNotEmpty() || p.myAvatar.isNotEmpty()) {
                p.profilePending = true
                AvatarSync.saved(app, offlineNote = false)
            }
        }
        runCatching { GroupLine.restart(app) }
    }
}

/** Runs an action at once, or on a phone whose account moved away after the person agreed to a new account. */
class StartNewGate internal constructor(private val ctx: Context, private val ask: (() -> Unit) -> Unit) {
    fun go(action: () -> Unit) {
        if (ParkedRules.asksFirst(AccountData.parked(ctx))) ask(action) else action()
    }
}

/**
 * The gate of the actions that need the account, for a screen: on a phone whose account moved to another phone the
 * question "התחל חשבון חדש בטלפון הזה" shows over the screen, and on "התחל חשבון חדש" the phone starts a new account
 * and the action goes on. "ביטול" leaves everything as it was. The phone is asked only at the tap.
 */
@Composable
fun rememberStartNewGate(): StartNewGate {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val gate = remember(ctx) { StartNewGate(ctx) { waiting = it } }
    waiting?.let { action ->
        AskDialog(
            title = stringResource(R.string.mv_start_new), confirm = stringResource(R.string.mv_start_new_go),
            onConfirm = {
                waiting = null
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { StartNew.go(ctx) } }
                    action()
                }
            },
            dismiss = stringResource(R.string.cancel), onDismiss = { waiting = null },
        ) {
            DialogText(stringResource(R.string.w7_parked_why))
            DialogText(stringResource(R.string.mv_start_new_ask))
        }
    }
    return gate
}
