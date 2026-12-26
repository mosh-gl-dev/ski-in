package app.skiin.history

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** How far an import has come. Counts only: nothing of the content of a recording is shown. */
sealed interface ImportState {
    data object Idle : ImportState
    data object Working : ImportState
    data class Done(val added: Int, val kept: Int, val lines: Int, val reading: Boolean) : ImportState
    data object Failed : ImportState
}

/**
 * A development screen: the one-time import of a recording file of the first app, picked by the user. The days
 * in it become day files of this app and are then read like any day recorded here.
 */
@Composable
fun ImportScreen(state: ImportState, onBack: () -> Unit, onPick: () -> Unit) {
    Page(gap = 16.dp) {
        TopBar(stringResource(R.string.dev_import), onBack)
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 10.dp) {
            Txt(stringResource(R.string.imp_text), 14.5f, color = Ink.Dim, line = 21f)
            when (state) {
                ImportState.Idle -> {}
                ImportState.Working -> Txt(stringResource(R.string.imp_working), 14.5f, color = Ink.Primary, weight = 700, line = 21f)
                ImportState.Failed -> Txt(stringResource(R.string.imp_failed), 14.5f, color = Ink.Bad, weight = 700, line = 21f)
                is ImportState.Done -> {
                    Txt(stringResource(R.string.imp_done, state.added, state.kept, state.lines), 14.5f, weight = 700, line = 21f)
                    Txt(stringResource(if (state.reading) R.string.imp_reading else R.string.imp_ready), 14.5f, color = Ink.Dim, line = 21f)
                }
            }
        }
        PrimaryButton(stringResource(R.string.imp_pick), onPick, enabled = state != ImportState.Working, arrow = false)
    }
}
