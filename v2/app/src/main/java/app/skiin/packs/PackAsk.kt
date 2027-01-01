package app.skiin.packs

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.skiin.R
import app.skiin.core.packs.PackGate
import app.skiin.core.packs.PackNet
import app.skiin.core.packs.PackPlan
import app.skiin.core.packs.QueueItem
import app.skiin.core.packs.gate
import app.skiin.sites.SiteText
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the download question shows now. */
sealed interface AskStep {
    /** The server's sizes are asked for (only when none were ever kept). */
    data object Loading : AskStep

    /** "אין קליטה. אפשר להוריד את המפה כשתחזור קליטה. ההקלטה ממשיכה". */
    data object Offline : AskStep

    /** The site is in no country pack: "המפה של האתר הזה עוד לא מוכנה". */
    data object NotReady : AskStep

    /** The one download question of the app (rule 11): the country, its sites and the MB. */
    data class Ask(val cc: String, val sites: Int, val bytes: Long) : AskStep

    /** "אין מספיק מקום במכשיר. חסרים [X] MB". */
    data class NoSpace(val mb: Long) : AskStep

    /** The mobile-data confirmation; [now] and [wait] are its two answers. */
    class Cellular(val bytes: Long, val now: () -> Unit, val wait: () -> Unit) : AskStep
}

/**
 * The download question of spec 10, rule 11, one for the whole app: the globe's card, the site page and "מפות ואחסון"
 * all go through it. It checks in the rule's order (reception, room, mobile data) and queues the download only after
 * an explicit "הורד". [onStarted] hears the country once its download is queued.
 */
@Stable
class PackAsk internal constructor(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val onStarted: (String) -> Unit,
) {
    var step by mutableStateOf<AskStep?>(null)
        private set

    fun close() {
        step = null
    }

    /** "פתח את המפה" of site [id] whose map is not on the phone. */
    fun site(id: String) {
        step = AskStep.Loading
        scope.launch {
            val next = withContext(Dispatchers.IO) { resolve(id) }
            // a question closed while the sizes were asked for stays closed
            if (step == AskStep.Loading) step = next
        }
    }

    /** "הורד" or "עדכן" of country [cc]: the checks of rule 11, then the download. */
    fun country(cc: String) {
        scope.launch {
            // the summary, the network and the free room are read off the main thread, once
            val s = withContext(Dispatchers.IO) { PackSummary.read(ctx) }
            val bytes = s.plan(cc)?.fetchBytes ?: 0L
            step = when (PackPlan.gate(s.net, bytes, s.freeBytes)) {
                PackGate.Offline -> AskStep.Offline
                PackGate.NoSpace -> AskStep.NoSpace(PackPlan.shortMb(bytes, s.freeBytes))
                PackGate.Cellular -> AskStep.Cellular(bytes, now = { start(cc, cellular = true) }, wait = { start(cc, cellular = false) })
                PackGate.Go -> {
                    start(cc, cellular = false)
                    null
                }
            }
        }
    }

    /** "הורד בסלולר" of a download that waits for Wi-Fi: the same confirmation, and it goes on on mobile data. */
    fun cellular(cc: String, bytes: Long) {
        step = AskStep.Cellular(
            bytes,
            now = {
                PackDownloads.allowCellular(ctx, QueueItem.ofCountry(cc))
                step = null
            },
            wait = { step = null },
        )
    }

    private fun start(cc: String, cellular: Boolean) {
        PackDownloads.downloadCountry(ctx, cc, cellular)
        step = null
        onStarted(cc)
    }

    /** Blocking: where site [id] stands, asking the server for its index only when none was ever kept. */
    private fun resolve(id: String): AskStep {
        val c = ctx.applicationContext
        if (PackLocal.index(c) == null) PackDownloads.refreshIndex(c)
        else scope.launch(Dispatchers.IO) { PackDownloads.refreshIndex(c) }
        val index = PackLocal.index(c)
        val net = PackNets.now(c)
        if (index == null) return if (net == PackNet.None) AskStep.Offline else AskStep.NotReady
        val cc = index.countryOf(id) ?: return AskStep.NotReady
        if (net == PackNet.None) return AskStep.Offline
        val plan = PackSummary.read(c).plan(cc) ?: return AskStep.NotReady
        return AskStep.Ask(cc, plan.sites, plan.fetchBytes)
    }
}

/** The download question of this screen. Draw its dialogs with [PackAskDialogs]. */
@Composable
fun rememberPackAsk(onStarted: (String) -> Unit): PackAsk {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val started by rememberUpdatedState(onStarted)
    return remember { PackAsk(ctx, scope) { started(it) } }
}

/** The dialogs of [ask], whichever step it is at. */
@Composable
fun PackAskDialogs(ask: PackAsk) {
    val ok = stringResource(R.string.pack_ok)
    val cannot = stringResource(R.string.pack_cannot_title)
    when (val s = ask.step) {
        null -> Unit
        AskStep.Loading -> AskDialog(stringResource(R.string.pack_loading), stringResource(R.string.pack_cancel), ask::close, null, ask::close) {}
        AskStep.Offline -> AskDialog(cannot, ok, ask::close, null, ask::close) { DialogText(stringResource(R.string.pack_offline)) }
        AskStep.NotReady -> AskDialog(cannot, ok, ask::close, null, ask::close) { DialogText(stringResource(R.string.pack_not_ready)) }
        is AskStep.NoSpace -> AskDialog(cannot, ok, ask::close, null, ask::close) {
            DialogText(stringResource(R.string.pack_no_space, PackText.mbWhole(s.mb)))
        }
        is AskStep.Ask -> AskDialog(
            stringResource(R.string.pack_ask_title, SiteText.country(s.cc)), stringResource(R.string.pack_ask_download),
            { ask.country(s.cc) }, stringResource(R.string.pack_ask_later), ask::close,
        ) {
            DialogText(stringResource(R.string.pack_ask_body, pluralStringResource(R.plurals.pack_sites, s.sites, s.sites), PackText.mb(s.bytes)))
            DialogText(stringResource(R.string.pack_ask_note), dim = true)
        }
        is AskStep.Cellular -> CellularDialog(s.bytes, s.now, s.wait, onOutside = ask::close)
    }
}

/** "ההורדה תשתמש ב-[N] MB מהחבילה הסלולרית. להוריד עכשיו?" with "הורד עכשיו" and "חכה ל-Wi-Fi" (rule 11). */
@Composable
fun CellularDialog(bytes: Long, onNow: () -> Unit, onWait: () -> Unit, onOutside: () -> Unit) {
    AskDialog(
        stringResource(R.string.pack_cell_title), stringResource(R.string.pack_cell_now), onNow,
        stringResource(R.string.pack_cell_wait), onWait, onOutside = onOutside,
    ) { DialogText(stringResource(R.string.pack_cell_body, PackText.mb(bytes))) }
}
