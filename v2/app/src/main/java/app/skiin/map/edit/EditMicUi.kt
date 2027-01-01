package app.skiin.map.edit

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.R
import app.skiin.ui.PillButton
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import app.skiin.ui.inkStyle

/** The taps of the edit microphone. */
internal class MicActions(
    val onMic: () -> Unit = {},
    val onKeyboard: () -> Unit = {},
    val onSend: (String) -> Unit = {},
    val onPick: (MicOption) -> Unit = {},
    val onAccept: () -> Unit = {},
    val onReject: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOff: () -> Unit = {},
    val onCamera: () -> Unit = {},
    val onGallery: () -> Unit = {},
    val onSendPhoto: (String) -> Unit = {},
    /** "ההצעות שלי" at the bottom of every card (spec 11); null draws no link. */
    val onMyItems: (() -> Unit)? = null,
)

/** Icons the design canvas has none of (ui.Icons belongs to the screen session): the same 24-box line style. */
internal object MicIcons {
    val Mic = IconDef("M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3M8.5 21h7")
    val Keyboard = IconDef(
        "M5.5 6h13A2.5 2.5 0 0 1 21 8.5v7a2.5 2.5 0 0 1-2.5 2.5h-13A2.5 2.5 0 0 1 3 15.5v-7A2.5 2.5 0 0 1 5.5 6z" +
            "M7 10h.01M10.3 10h.01M13.7 10h.01M17 10h.01M8 14.2h8",
    )
    val Close = IconDef("M6.5 6.5l11 11M17.5 6.5l-11 11")
    val Camera = IconDef(
        "M4.5 7.5h3l1.6-2.2h5.8l1.6 2.2h3A1.5 1.5 0 0 1 21 9v9a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18V9a1.5 1.5 0 0 1 1.5-1.5z" +
            "M12 10a3.4 3.4 0 1 0 0 6.8a3.4 3.4 0 1 0 0-6.8z",
    )
    val Gallery = IconDef(
        "M5 4.5h14A1.5 1.5 0 0 1 20.5 6v12a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 18V6A1.5 1.5 0 0 1 5 4.5z" +
            "M3.5 16l4.5-4.5 3.5 3.5 2.5-2.5 6.5 6.5M15.5 8.5h.01",
    )
}

/**
 * Everything the microphone draws, from [ui] alone (so the screenshots can draw every state). It fills the space it
 * is given and lets touches through where it draws nothing. [bottomInset] = the part of the system bars / keyboard
 * that covers the bottom of that space. [draft] = text already in the box (screenshots).
 */
@Composable
internal fun EditMicContent(
    ui: MicUi, undoOpen: Boolean, voice: Boolean, act: MicActions, modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp, draft: String = "", photoThumb: ImageBitmap? = null,
) {
    Box(modifier.fillMaxSize()) {
        val sheet = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .padding(start = EditConst.SHEET_MARGIN_DP.dp, end = EditConst.SHEET_MARGIN_DP.dp, bottom = EditConst.SHEET_MARGIN_DP.dp + bottomInset)
        when (ui) {
            is MicUi.Typing -> TypingCard(ui, voice, act, sheet, draft)
            is MicUi.Photo -> PhotoCard(ui, photoThumb, act, sheet, draft)
            is MicUi.Proposal -> ProposalCard(ui, act, sheet)
            is MicUi.Saved -> SavedCard(ui, undoOpen, act, sheet)
            is MicUi.Message -> MessageCard(ui, act, sheet)
            else -> Row(
                Modifier.align(Alignment.BottomEnd).padding(end = EditConst.MIC_END_DP.dp, bottom = EditConst.MIC_BOTTOM_DP.dp + bottomInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                // right to left: the last child is at the end edge, so the round button stays in the corner
                when (ui) {
                    is MicUi.Thinking -> ThinkingPill(act)
                    is MicUi.Off -> {
                        SmallPill(EditTexts.OFF_SHORT, Ink.Surface.copy(alpha = 0.92f), Ink.Dim, act.onOff)
                        MicButton(enabled = false, voice = true, onTap = act.onOff, onLong = act.onOff, state = EditTexts.STATE_OFF)
                    }
                    MicUi.Loading -> MicButton(enabled = false, voice = true, onTap = {}, onLong = {}, Modifier.alpha(0.6f), EditTexts.STATE_LOADING)
                    else -> {
                        if (undoOpen) SmallPill(EditTexts.UNDO_LAST, Ink.AmberSoft, Ink.Amber, act.onUndo)
                        if (voice) RoundChip(MicIcons.Keyboard, EditTexts.KEYBOARD_DESC, act.onKeyboard)
                        RoundChip(MicIcons.Camera, EditTexts.CAMERA_DESC, act.onCamera)
                        MicButton(enabled = true, voice = voice, onTap = act.onMic, onLong = act.onKeyboard)
                    }
                }
            }
        }
    }
}

/**
 * Takes every touch on what it is put on: Compose gives a touch to the first sibling with pointer input under it,
 * so a card with this never lets a tap or a drag through to the map below; its own buttons see the touch first.
 */
internal fun Modifier.swallowTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        do {
            val e = awaitPointerEvent()
            e.changes.forEach { if (!it.isConsumed) it.consume() }
        } while (e.changes.any { it.pressed })
    }
}

/** The floating round button: tap speaks, a long press types. [state] = what TalkBack says when it is not usable. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MicButton(
    enabled: Boolean, voice: Boolean, onTap: () -> Unit, onLong: () -> Unit, modifier: Modifier = Modifier, state: String? = null,
) {
    val size = EditConst.MIC_DP.dp
    Box(
        modifier.size(size).shadow(6.dp, CircleShape).clip(CircleShape).background(if (enabled) Ink.Primary else Ink.Chip)
            .combinedClickable(role = Role.Button, onLongClickLabel = EditTexts.KEYBOARD_DESC, onLongClick = onLong, onClick = onTap)
            .semantics {
                contentDescription = if (voice) EditTexts.MIC_DESC else EditTexts.KEYBOARD_DESC
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) { LineIcon(if (voice) MicIcons.Mic else MicIcons.Keyboard, 26.dp, if (enabled) Ink.OnPrimary else Ink.Dim) }
}

/** A round chip drawn [EditConst.CHIP_DP] wide with a [EditConst.TOUCH_DP] touch target. */
@Composable
private fun RoundChip(icon: IconDef, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, bg: Color = Ink.Surface) {
    Box(
        modifier.size(EditConst.TOUCH_DP.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(EditConst.CHIP_DP.dp).clip(CircleShape).background(bg.copy(alpha = 0.94f)).border(1.dp, Ink.LineHi, CircleShape),
            contentAlignment = Alignment.Center,
        ) { LineIcon(icon, 20.dp, Ink.Text) }
    }
}

/** A pill drawn [height] high inside a touch target at least [EditConst.TOUCH_DP] high. */
@Composable
private fun TouchPill(
    text: String, bg: Color, fg: Color, onClick: () -> Unit, height: Dp = EditConst.CHIP_DP.dp, pad: Dp = 14.dp, size: Float = 14f,
    border: Boolean = true,
) {
    Box(
        Modifier.heightIn(min = EditConst.TOUCH_DP.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = height).clip(RoundedCornerShape(50)).background(bg)
                .then(if (border) Modifier.border(1.dp, Ink.LineHi, RoundedCornerShape(50)) else Modifier)
                .padding(horizontal = pad, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(text, size, color = fg, weight = 700, maxLines = 1) }
    }
}

@Composable
private fun SmallPill(text: String, bg: Color, fg: Color, onClick: () -> Unit) = TouchPill(text, bg, fg, onClick)

/** "חושב…" with a way out. Takes every touch on it. */
@Composable
private fun ThinkingPill(act: MicActions) {
    Row(
        Modifier.swallowTouches().clip(RoundedCornerShape(50)).background(Ink.Surface.copy(alpha = 0.96f))
            .border(1.dp, Ink.LineHi, RoundedCornerShape(50)).padding(start = 16.dp, end = 2.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Ink.Primary, strokeWidth = 2.dp, trackColor = Ink.LineHi)
        Txt(EditTexts.THINKING, 15f, weight = 700)
        TouchPill(EditTexts.CANCEL, Ink.Chip, Ink.Text, act.onCancel, height = 36.dp, size = 14.5f, border = false)
    }
}

// ---------------------------------------------------------------- the cards

/** A card at the bottom. It takes every touch on it (nothing reaches the map below) and is a pane for TalkBack. */
@Composable
private fun SheetCard(modifier: Modifier, onClose: (() -> Unit)?, onMyItems: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier.swallowTouches().shadow(10.dp, shape).clip(shape).background(Ink.Surface).border(1.dp, Ink.Line, shape)
            .semantics { paneTitle = EditTexts.PANE_EDIT },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
            // spec 11: "ההצעות שלי" is always there, at the bottom of the sheet
            if (onMyItems != null) TextLink(stringResource(R.string.edit_my_proposals), onMyItems)
        }
        if (onClose != null) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(2.dp).size(EditConst.TOUCH_DP.dp).clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = EditTexts.CLOSE },
                contentAlignment = Alignment.Center,
            ) { LineIcon(MicIcons.Close, 18.dp, Ink.Dim) }
        }
    }
}

/** Title text that leaves room for the close button at the end; read out when it appears (a polite live region). */
@Composable
private fun Title(text: String, color: Color = Ink.Text) =
    Txt(text, 16.5f, Modifier.padding(end = 44.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = color, weight = 700, line = 23f)

@Composable
private fun Lines(lines: List<String>, color: Color = Ink.Text) {
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (l in lines) Txt("• $l", 14.5f, color = color, line = 20f)
    }
}

@Composable
private fun TypingCard(ui: MicUi.Typing, voice: Boolean, act: MicActions, modifier: Modifier, draft: String) {
    var text by rememberSaveable(ui) { mutableStateOf(draft) }   // survives a rotation
    val focus = remember { FocusRequester() }
    // spec 11: under 5 characters "שלח" is off; a short answer to the model's question is fine ("B3")
    val ready = text.isNotBlank() && (ui.askHe != null || app.skiin.core.sitedoc.ops.edit.EditClean.serverLength(text) >=
        app.skiin.core.sitedoc.ops.edit.EditConst.TYPED_MIN)
    val send = { if (ready) act.onSend(text) }
    SheetCard(modifier, act.onDismiss, act.onMyItems) {
        Title(ui.askHe ?: EditTexts.SPEECH_PROMPT)
        ui.noteHe?.let { Txt(it, 13.5f, color = Ink.Warn, line = 19f) }
        if (ui.options.isNotEmpty()) {
            Txt(EditTexts.ASK_PICK, 13.5f, color = Ink.Dim)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (o in ui.options) TouchPill(o.label, Ink.Chip, Ink.Text, { act.onPick(o) }, height = 38.dp, size = 14.5f, border = false)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Bg)
                    .border(1.dp, Ink.LineHi, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) Txt(EditTexts.TYPE_HINT, 15f, color = Ink.Dim, maxLines = 1)
                BasicTextField(
                    text, { text = app.skiin.core.sitedoc.ops.edit.EditClean.fit(text, it) }, Modifier.fillMaxWidth().focusRequester(focus),
                    textStyle = inkStyle(15f, color = Ink.Text), cursorBrush = SolidColor(Ink.Primary), maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
            }
            if (voice) RoundChip(MicIcons.Mic, EditTexts.MIC_DESC, act.onMic, bg = Ink.Chip)
            Box(
                Modifier.size(EditConst.TOUCH_DP.dp).clip(CircleShape).background(if (!ready) Ink.Chip else Ink.Primary)
                    .clickable(enabled = ready, role = Role.Button, onClick = send)
                    .semantics { contentDescription = EditTexts.SEND },
                contentAlignment = Alignment.Center,
            ) { LineIcon(Icons.Forward, 22.dp, if (!ready) Ink.Dim else Ink.OnPrimary) }
        }
    }
    // open with the keyboard up, except when the card shows a question with answers to tap
    LaunchedEffect(ui) { if (ui.options.isEmpty()) runCatching { focus.requestFocus() } }
}

/** The photo before it is sent: its picture, optional words, send; or take another / pick one from the gallery. */
@Composable
private fun PhotoCard(ui: MicUi.Photo, thumb: ImageBitmap?, act: MicActions, modifier: Modifier, draft: String) {
    var text by rememberSaveable(ui) { mutableStateOf(draft) }
    val send = { act.onSendPhoto(text) }
    SheetCard(modifier, act.onDismiss, act.onMyItems) {
        Title(EditTexts.PHOTO_TITLE)
        ui.noteHe?.let { Txt(it, 13.5f, color = Ink.Warn, line = 19f) }
        if (thumb != null) {
            Image(
                thumb, null,
                Modifier.fillMaxWidth().height(EditConst.PHOTO_CARD_DP.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Bg),
                contentScale = ContentScale.Fit,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Bg)
                    .border(1.dp, Ink.LineHi, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) Txt(EditTexts.PHOTO_HINT, 15f, color = Ink.Dim, maxLines = 1)
                BasicTextField(
                    text, { text = app.skiin.core.sitedoc.ops.edit.EditClean.fit(text, it) }, Modifier.fillMaxWidth(),
                    textStyle = inkStyle(15f, color = Ink.Text), cursorBrush = SolidColor(Ink.Primary), maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
            }
            RoundChip(MicIcons.Gallery, EditTexts.GALLERY_DESC, act.onGallery, bg = Ink.Chip)
            RoundChip(MicIcons.Camera, EditTexts.RETAKE_DESC, act.onCamera, bg = Ink.Chip)
            Box(
                Modifier.size(EditConst.TOUCH_DP.dp).clip(CircleShape).background(Ink.Primary)
                    .clickable(role = Role.Button, onClick = send)
                    .semantics { contentDescription = EditTexts.SEND },
                contentAlignment = Alignment.Center,
            ) { LineIcon(Icons.Forward, 22.dp, Ink.OnPrimary) }
        }
        Txt(EditTexts.PHOTO_PRIVACY, 12.5f, color = Ink.Dim, line = 17f)
    }
}

@Composable
private fun ProposalCard(ui: MicUi.Proposal, act: MicActions, modifier: Modifier) {
    SheetCard(modifier, act.onReject, act.onMyItems) {
        Txt("“${ui.say}”", 13.5f, Modifier.padding(end = 44.dp), color = Ink.Dim, maxLines = 2)
        Title(ui.replyHe)
        if (ui.summaryHe.isNotEmpty()) {
            Txt(EditTexts.CHANGES, 13.5f, color = Ink.Dim)
            Lines(ui.summaryHe)
        }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(EditTexts.ACCEPT, Ink.Primary, Ink.OnPrimary, act.onAccept, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
            PillButton(EditTexts.CANCEL, Ink.Chip, Ink.Text, act.onReject, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
        }
    }
}

@Composable
private fun SavedCard(ui: MicUi.Saved, undoOpen: Boolean, act: MicActions, modifier: Modifier) {
    SheetCard(modifier, act.onDismiss, act.onMyItems) {
        Title(ui.messageHe, Ink.Good)
        Lines(ui.summaryHe)
        Lines(ui.warningsHe, Ink.Warn)
        ui.noteHe?.let { Txt(it, 13.5f, color = Ink.Dim, line = 19f) }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (undoOpen) PillButton(EditTexts.UNDO_LAST, Ink.AmberSoft, Ink.Amber, act.onUndo, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
            PillButton(EditTexts.CLOSE, Ink.Chip, Ink.Text, act.onDismiss, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
        }
    }
}

@Composable
private fun MessageCard(ui: MicUi.Message, act: MicActions, modifier: Modifier) {
    val color = when (ui.tone) {
        MicTone.Info -> Ink.Text
        MicTone.Warn -> Ink.Warn
        MicTone.Bad -> Ink.Bad
    }
    SheetCard(modifier, act.onDismiss, act.onMyItems) {
        Title(ui.textHe, color)
        ui.hintHe?.let { Txt(it, 13.5f, color = Ink.Dim, line = 19f) }
        Lines(ui.lines)
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.retry) PillButton(EditTexts.RETRY, Ink.Primary, Ink.OnPrimary, act.onRetry, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
            PillButton(EditTexts.CLOSE, Ink.Chip, Ink.Text, act.onDismiss, Modifier.weight(1f), height = EditConst.TOUCH_DP.dp)
        }
    }
}
