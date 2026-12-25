package app.skiin.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R

/** What stands where a screen of the spec is not built yet: its name and a plain sentence. */
@Composable
fun SoonCard(modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 4.dp) {
        Txt(stringResource(R.string.soon_title), 16f, weight = 700)
        Txt(stringResource(R.string.soon_text), 13.5f, color = Ink.Dim, line = 20f)
    }
}

/** A whole screen for a part that is not built yet, reached from a row or a tile. */
@Composable
fun SoonScreen(title: String, onBack: () -> Unit) {
    Page(gap = 16.dp) {
        TopBar(title, onBack)
        SoonCard()
    }
}
