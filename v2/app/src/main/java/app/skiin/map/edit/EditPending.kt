package app.skiin.map.edit

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.skiin.R
import app.skiin.community.MyProposalsRepo
import app.skiin.core.sitedoc.ops.edit.PendingMark
import app.skiin.core.sitedoc.ops.edit.PendingStore
import app.skiin.map3d.PendingOverlay
import app.skiin.map3d.PendingShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * "ההצעות שלי" at the bottom of the edit sheet (spec 11): what the link opens. The route that shows the map provides
 * it (ui/MapRoutes.kt), so the map screen in between does not have to pass it on. Null: no link is drawn (a
 * preview, a screenshot).
 */
val LocalEditMyItems = compositionLocalOf<(() -> Unit)?> { null }

/** My own map proposals that wait for a decision, between the edit model and the map (spec 11; spec 10, rule 21). */
object EditPending {
    /** The marks as the two map views draw them, with [tag] ("ממתין לאישור"). Null when nothing waits. */
    fun overlay(marks: List<PendingMark>, tag: String): PendingOverlay? {
        if (marks.isEmpty()) return null
        return PendingOverlay(
            marks.map { m ->
                val lines = m.lines.map { l ->
                    IntArray(l.size * 2) { i -> (if (i % 2 == 0) l[i / 2].e else l[i / 2].n).roundToInt() }
                }
                val at = m.point
                if (at != null) PendingShape(lines, m.tag.e, m.tag.n, point = true, pointE = at.e, pointN = at.n)
                else PendingShape(lines, m.tag.e, m.tag.n)
            },
            tag,
        )
    }

    /**
     * For the code that learns a decision (the list of "התרומות שלי", a notification): the server approved or
     * rejected the proposal [proposal] (its id from POST /v1/edit/submit) of [site], so its dashed mark goes; the
     * open map drops it at its next check. Blocking (a small file): call it off the main thread. True when the
     * proposal was waiting on this phone.
     */
    fun decided(context: Context, site: String, proposal: String): Boolean = try {
        PendingStore(EditSetup.sentFile(AndroidEditFiles(context), site)).decided(proposal)
    } catch (_: Exception) {
        false
    }

    /**
     * The server's ids of every proposal that waits for a decision on this phone, of all sites (the files next to
     * the personal layers). Blocking (a few small files): call it off the main thread. Empty when nothing waits.
     */
    fun waiting(context: Context): Set<String> = try {
        val end = EditConst.sentFileName("")
        AndroidEditFiles(context).personalDir.listFiles { f -> f.isFile && f.name.endsWith(end) }.orEmpty()
            .flatMap { f -> PendingStore(f).list().map { it.proposal } }.filter { it.isNotEmpty() }.toSet()
    } catch (_: Exception) {
        emptySet()
    }
}

/**
 * The dashed marks of my waiting proposals on the map of [site], from the same model the edit microphone of that
 * site uses (so a proposal shows its mark as soon as the server took it). Null when nothing waits or there is no
 * activity (a preview).
 */
@Composable
fun pendingOverlay(site: String): PendingOverlay? {
    val context = LocalContext.current
    val model = remember(site, context) { EditMicStore.of(context)?.model(site, context) }
    // the map of a site opened: what the server decided about my proposals takes their marks off (asked at most once
    // in 10 minutes, quiet without reception); the model drops a decided mark at its next check of the file
    LaunchedEffect(site, model) {
        if (model != null) withContext(Dispatchers.IO) { MyProposalsRepo.refresh(context.applicationContext) }
    }
    val marks = model?.pending ?: emptyList()
    val tag = stringResource(R.string.edit_pending_tag)
    return remember(marks, tag) { EditPending.overlay(marks, tag) }
}
