package app.skiin.site

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.R
import app.skiin.ui.Ink
import app.skiin.ui.PillButton
import app.skiin.ui.Txt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/**
 * Holds the site channel while the map of [site] is on screen (started), asks for a map update at each opening of
 * the map (spec 12), and tells the channel that a question is to be a card and not a notification.
 */
@Composable
fun HoldSiteChannel(site: String) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, site) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val me = Any()
            SiteChannel.hold(context, me, site)
            SiteChannel.mapShown(true)
            MapUpdates.check(context, site, opening = true)
            MapUpdates.pendingNote(context, site)
            try {
                awaitCancellation()
            } finally {
                SiteChannel.mapShown(false)
                SiteChannel.drop(me)
            }
        }
    }
}

/**
 * The lines the site channel puts at the top of the map: "המפה עודכנה: [N] שינויים" once after an update, and "מצב
 * המסלולים עודכן לפני [N] דק׳" while the state of runs and lifts is older than 15 minutes (spec 12).
 */
@Composable
fun SiteMapLines(site: String, nowMs: Long) {
    val context = LocalContext.current
    val ui by SiteChannel.ui.collectAsStateWithLifecycle()
    val note by MapUpdates.note.collectAsStateWithLifecycle()
    val n = note?.takeIf { it.site == site }
    LaunchedEffect(n) {
        if (n == null) return@LaunchedEffect
        delay(SiteRules.MAP_NOTE_MS)
        MapUpdates.noteSeen(context, site)
    }
    if (n != null) {
        Txt(
            if (n.count != null && n.count > 0) pluralStringResource(R.plurals.site_map_updated, n.count, n.count)
            else stringResource(R.string.site_map_updated_plain),
            13f, color = Ink.Good, weight = 700,
        )
    }
    if (ui.site == site && ui.freshMs > 0 && nowMs - ui.freshMs > SiteRules.STALE_MS) {
        Txt(stringResource(R.string.site_status_age, ((nowMs - ui.freshMs) / 60_000L).toInt()), 13f, color = Ink.Warn)
    }
}

/**
 * The question card at the bottom of the map (spec 11): the server's question, its answer buttons (56 dp high),
 * X that closes it without an answer, and after an answer the thank-you line for 3 seconds.
 */
@Composable
fun SiteQuestionCard(site: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val ui by SiteChannel.ui.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ui.thanksUntil) {
        now = System.currentTimeMillis()
        if (ui.thanksUntil > now) {
            delay(ui.thanksUntil - now)
            now = System.currentTimeMillis()
        }
    }
    val q = ui.card?.takeIf { ui.site == site }
    val shape = RoundedCornerShape(16.dp)
    if (q != null) {
        Column(
            modifier.fillMaxWidth().clip(shape).background(Ink.Surface.copy(alpha = 0.96f)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Txt(q.text, 16f, Modifier.weight(1f), weight = 700)
                val close = stringResource(R.string.site_card_close)
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable { SiteChannel.dismissed(context, q.id) }
                        .semantics { contentDescription = close },
                    contentAlignment = Alignment.Center,
                ) { Txt("✕", 18f, color = Ink.Dim) }
            }
            // three or four buttons: two to a row, so each stays big enough for gloves
            q.answers.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { a ->
                        PillButton(
                            a.he, if (a.key == "unknown") Ink.Chip else Ink.Primary, if (a.key == "unknown") Ink.Text else Ink.OnPrimary,
                            { SiteChannel.answered(context, q.id, a.key, ui.cardWeight, q.closes, fromCard = true) },
                            Modifier.weight(1f).heightIn(min = 56.dp), height = 56.dp, pad = 10.dp,
                        )
                    }
                    if (row.size == 1) Box(Modifier.weight(1f))
                }
            }
        }
    } else if (ui.thanksUntil > now) {
        Box(modifier.fillMaxWidth().clip(shape).background(Ink.GoodSoft).padding(14.dp)) {
            Txt(stringResource(R.string.site_thanks), 15f, color = Ink.GoodText, weight = 700)
        }
    }
}
