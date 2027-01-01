package app.skiin.avatar

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.skiin.R
import app.skiin.core.avatar.Avatar
import app.skiin.group.GroupRepo

/** The editor survives a turn of the phone: the five values as text. */
private val editSaver = Saver<AvatarEdit, List<String>>(
    save = { listOf(it.name, it.avatar.encode(), it.savedName, it.savedAvatar.encode(), it.neverSaved.toString()) },
    restore = {
        AvatarEdit(it[0], Avatar.decode(it[1]) ?: Avatar.DEFAULT, it[2], Avatar.decode(it[3]) ?: Avatar.DEFAULT, it[4] == "true")
    },
)

/**
 * "הדמות שלי" with the phone's storage and the server behind it. [nameFirst]: the name field takes the keyboard at
 * once. [nameNeeded]: opened to give a name before an action (spec 10, rule 2), so "שמור" asks for a name. The two
 * are apart: "החשבון שלי" opens on the name field with no action waiting, and there a figure is saved without a name
 * like anywhere else (spec 05). [done] closes the screen: "חזרה" without changes, "שמור", "אל תשמור" (spec 05: back
 * to where it was opened from).
 */
@Composable
fun AvatarRoute(nameFirst: Boolean, nameNeeded: Boolean, done: () -> Unit) {
    val context = LocalContext.current
    remember { MyAvatar.load(context) }
    var edit by rememberSaveable(stateSaver = editSaver) {
        // the name the server knows, when this phone never saved one (it was given in the group's dialog)
        val name = MyAvatar.name.ifEmpty { GroupRepo.state.value.myName }
        mutableStateOf(AvatarEdit.open(name, if (MyAvatar.saved) MyAvatar.avatar else null))
    }
    var nameError by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(nameFirst) { if (nameFirst) runCatching { focus.requestFocus() } }

    fun save() {
        asking = false
        // opened for the name: "שמור" without one would go back to the action that still cannot go on
        if (!edit.nameOkFor(nameNeeded)) {
            nameError = true
            return
        }
        if (!edit.needsSave) return done()
        if (!MyAvatar.save(context, edit.nameToSave, edit.avatar)) {
            saveFailed = true                       // the choices stay on the screen
            return
        }
        AvatarSync.saved(context)
        done()
    }
    val back = { if (edit.dirty) asking = true else done() }

    BackHandler(enabled = edit.dirty) { asking = true }
    AvatarScreen(
        edit, nameError, saveFailed,
        AvatarActions(
            back = back,
            name = { edit = edit.copy(name = it) },
            pick = { edit = edit.copy(avatar = it) },
            surprise = { edit = edit.copy(avatar = edit.avatar.surprise()) },
            save = ::save,
        ),
        nameFocus = focus,
        nameNeeded = nameNeeded,
    ) { m -> AvatarPreview(edit.avatar, stringResource(R.string.av_preview), m) }
    if (asking) LeaveAsk(save = ::save, discard = { asking = false; done() }, stay = { asking = false })
}
