package app.skiin.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.RoundButton
import app.skiin.ui.TopBar

// The menu at the top of "ציר זמן של יום" and of "עמוד חופשה" (spec 06: "תפריט בראש המסך ... מציע מחיקה"), and the
// one question before a deletion (spec 10, rule 13: "כל מחיקה מבקשת אישור אחד שמפרט מה יימחק"). Built like the menu
// of "הקבוצה שלי": a round button beside the title that opens a short list under the bar.

/**
 * The top bar of a page of "הגלישות שלי". With [item] (the name of the deletion) a menu button stands at its end;
 * with null the bar is the plain one, as while the page is loading or shows that nothing was found.
 */
@Composable
fun MenuBar(title: String, onBack: () -> Unit, item: String?, onItem: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { TopBar(title, onBack) }
            if (item != null) RoundButton(Icons.Dots, stringResource(R.string.hdel_menu), { open = !open })
        }
        if (open && item != null) {
            Card(Modifier.fillMaxWidth(), bg = Ink.SurfaceHi, line = Ink.LineHi) {
                LinkRow(item, { open = false; onItem() }, chevron = false)
            }
        }
    }
}

/**
 * The question before a deletion: [title], [what] will be deleted, and what happens to the backup. When the day is
 * being recorded ([blocked]) there is no question, only why it cannot be deleted now.
 */
@Composable
fun DeleteAsk(title: String, what: String, confirm: String, blocked: Boolean, onConfirm: () -> Unit, onClose: () -> Unit) {
    if (blocked) {
        AskDialog(stringResource(R.string.hdel_rec_title), stringResource(R.string.close), onClose, dismiss = null, onDismiss = onClose) {
            DialogText(stringResource(R.string.hdel_rec_text))
        }
        return
    }
    AskDialog(title, confirm, onConfirm, stringResource(R.string.cancel), onClose) {
        DialogText(what)
        DialogText(stringResource(R.string.hdel_backup), dim = true)
    }
}

/** A deletion that did not go through whole. */
@Composable
fun DeleteFailed(onClose: () -> Unit) {
    AskDialog(stringResource(R.string.hdel_failed_title), stringResource(R.string.close), onClose, dismiss = null, onDismiss = onClose) {
        DialogText(stringResource(R.string.hdel_failed_text))
    }
}
