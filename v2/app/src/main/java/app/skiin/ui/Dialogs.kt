package app.skiin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/** What stands inside every question the app asks: a title, a body, and one or two answers under them. */
@Composable
fun DialogCard(
    title: String, confirm: String, onConfirm: () -> Unit, modifier: Modifier = Modifier,
    dismiss: String? = null, onDismiss: () -> Unit = {}, body: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(20.dp), gap = 14.dp) {
        Txt(title, 20f, Modifier.semantics { heading() }, weight = 800, line = 26f)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PrimaryButton(confirm, onConfirm, height = 56.dp, textSize = 17f, arrow = false)
            if (dismiss != null) TextLink(dismiss, onDismiss, color = Ink.Dim)
        }
    }
}

/** A question over the screen. Back and a tap outside answer with [onOutside]. */
@Composable
fun AskDialog(
    title: String, confirm: String, onConfirm: () -> Unit, dismiss: String?, onDismiss: () -> Unit,
    onOutside: () -> Unit = onDismiss, body: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onOutside) {
        SkiInTheme { DialogCard(title, confirm, onConfirm, dismiss = dismiss, onDismiss = onDismiss, body = body) }
    }
}

/** One paragraph of a dialog. */
@Composable
fun DialogText(text: String, dim: Boolean = false) {
    Txt(text, 14f, color = if (dim) Ink.Dim else Ink.Text, line = 21f)
}
