package app.skiin.transfer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.ui.Ink
import app.skiin.ui.TextLink
import app.skiin.ui.Txt

/** What the line about the restore after a move says. */
sealed interface RestoreSays {
    /** The backup is being compared with the phone. */
    data object Checking : RestoreSays
    /** "ימי הגלישה יורדים ברקע: יום N מתוך M". */
    data class Coming(val day: Int, val of: Int) : RestoreSays
    /** The days that came are being processed. */
    data object Reading : RestoreSays
    /** Not on Wi-Fi: the days wait for it, and may come now on mobile data ([mb] megabytes). */
    data class WaitsWifi(val mb: Long) : RestoreSays
    /** "נוספו N ימים, עודכנו K, M כבר היו". */
    data class Came(val added: Int, val updated: Int, val kept: Int) : RestoreSays
    /** Nothing of a restore shows now: where the days are brought down is said instead. */
    data object Hint : RestoreSays
}

/** The line of [RestoreLine] from the state of the flows, so a test can show it. */
object RestoreLineRules {
    fun says(t: TransferState): RestoreSays {
        val ask = t.ask
        val note = t.note
        return when {
            t.busy == Flow.Restore && t.reading -> RestoreSays.Reading
            t.busy == Flow.Restore && t.of == 0 -> RestoreSays.Checking
            t.busy == Flow.Restore -> RestoreSays.Coming(minOf(t.done + 1, t.of), t.of)
            ask is Ask.Cellular && ask.flow == Flow.Restore -> RestoreSays.WaitsWifi(ask.mb)
            note is Note.Result && note.flow == Flow.Restore -> RestoreSays.Came(note.count.added, note.count.updated, note.count.kept)
            else -> RestoreSays.Hint
        }
    }
}

/**
 * After a move between phones (spec 11, "החשבון שלי": "ימי הגלישה יורדים ברקע עם מד התקדמות, ב-Wi-Fi כברירת
 * מחדל"): how far the restore that the move started has come, on the screen that says "החשבון עבר לטלפון הזה".
 * On mobile data the days wait for Wi-Fi, and one link brings them now.
 */
@Composable
fun RestoreLine() {
    val ctx = LocalContext.current.applicationContext
    val t by TransferModel.state.collectAsStateWithLifecycle()
    when (val s = RestoreLineRules.says(t)) {
        RestoreSays.Checking -> Line(stringResource(R.string.tr_restore_checking))
        is RestoreSays.Coming -> Line(stringResource(R.string.w7_restore_coming, s.day, s.of))
        RestoreSays.Reading -> Line(stringResource(R.string.tr_reading))
        is RestoreSays.WaitsWifi -> {
            Txt(stringResource(R.string.w7_restore_waits), 13f, color = Ink.Dim, line = 19f)
            TextLink(stringResource(R.string.w7_restore_cell, s.mb.toInt()), onClick = { TransferModel.cellular(ctx, true) })
        }
        is RestoreSays.Came -> Txt(stringResource(R.string.tr_result, s.added, s.updated, s.kept), 13f, color = Ink.Dim, line = 19f)
        RestoreSays.Hint -> Txt(stringResource(R.string.mv_done_restore_hint), 13f, color = Ink.Dim, line = 19f)
    }
}

@Composable
private fun Line(text: String) {
    Txt(text, 13f, color = Ink.Primary, weight = 700, line = 19f)
}
