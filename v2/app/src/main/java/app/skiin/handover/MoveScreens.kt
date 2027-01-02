package app.skiin.handover

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.MoveProblem
import app.skiin.core.handover.Qr
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import app.skiin.ui.inkStyle

/** What "העברה לטלפון חדש" shows on the old phone. */
sealed interface MoveOut {
    data object Loading : MoveOut
    /** A live code with the time it has left; [qr] is the address for the QR, or null when no QR is shown. */
    data class Code(val code: String, val leftMs: Long, val qr: String?) : MoveOut
    /** "הקוד פג. צור קוד חדש". */
    data object Expired : MoveOut
    data class Failed(val why: MoveProblem) : MoveOut
    /** The code was used: "החשבון עבר לטלפון אחר". */
    data object Moved : MoveOut
}

/** The sentence of a problem of the move, for both phones. */
@Composable
fun moveProblemText(p: MoveProblem): String = stringResource(
    when (p) {
        MoveProblem.BAD_CODE -> R.string.mv_bad_code
        MoveProblem.NOT_FOUND -> R.string.mv_not_found
        MoveProblem.EXPIRED -> R.string.mv_expired
        MoveProblem.BLOCKED -> R.string.mv_blocked
        MoveProblem.TOO_MANY -> R.string.mv_too_many
        MoveProblem.OFFLINE -> R.string.acc_offline
        MoveProblem.OTHER -> R.string.mv_other
    },
)

/**
 * "העברה לטלפון חדש" on the old phone (spec 11): the 8 digits, large and in two fours, the clock that runs down from
 * 10:00, the QR of the same code, and "קוד חדש". The digits and the QR are never mirrored by the right-to-left screen.
 */
@Composable
fun MoveOutScreen(state: MoveOut, onNew: () -> Unit, onBack: () -> Unit) {
    Page(
        gap = 16.dp,
        pinned = {
            when (state) {
                MoveOut.Loading -> PrimaryButton(stringResource(R.string.mv_out_loading), onClick = {}, enabled = false, arrow = false)
                is MoveOut.Code, MoveOut.Expired -> PrimaryButton(stringResource(R.string.mv_out_new), onClick = onNew, arrow = false)
                is MoveOut.Failed -> PrimaryButton(
                    stringResource(R.string.mv_retry), onClick = onNew, enabled = state.why != MoveProblem.TOO_MANY, arrow = false,
                )
                MoveOut.Moved -> PrimaryButton(stringResource(R.string.mv_ok), onClick = onBack, arrow = false)
            }
        },
    ) {
        TopBar(stringResource(R.string.acc_to_new), onBack)
        if (state == MoveOut.Moved) {
            Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
                Txt(stringResource(R.string.mv_moved_title), 17f, weight = 800, line = 24f)
                Txt(stringResource(R.string.mv_moved_text), 14.5f, color = Ink.Dim, line = 21f)
            }
            return@Page
        }
        Txt(stringResource(R.string.mv_out_intro), 14.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 21f)
        when (state) {
            is MoveOut.Code -> {
                Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 16.dp, vertical = 20.dp)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        CodeDigits(state.code)
                        Txt(
                            stringResource(R.string.mv_out_left, MoveCode.clock(state.leftMs)), 14.5f,
                            color = if (state.leftMs < 60_000) Ink.Warn else Ink.Text, weight = 700, align = TextAlign.Center,
                        )
                        if (state.qr != null) {
                            QrImage(state.qr)
                            Txt(stringResource(R.string.mv_out_qr), 13f, color = Ink.Dim, line = 19f, align = TextAlign.Center)
                        }
                    }
                }
            }
            MoveOut.Expired -> Txt(stringResource(R.string.mv_expired), 15f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, weight = 700, line = 21f)
            is MoveOut.Failed -> Txt(moveProblemText(state.why), 15f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, weight = 700, line = 21f)
            else -> {}
        }
        Txt(stringResource(R.string.mv_out_warn), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 19f)
    }
}

/** The code in two fours, left to right whatever the screen's direction; the screen reader says the digits one by one. */
@Composable
private fun CodeDigits(code: String) {
    val spoken = stringResource(R.string.mv_out_code_desc, code.toList().joinToString(" "))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.clearAndSetSemantics { contentDescription = spoken },
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val half = MoveCode.DIGITS / 2
            Txt(code.take(half), 40f, weight = 900, spacing = 3f, maxLines = 1)
            Txt(code.drop(half), 40f, weight = 900, spacing = 3f, maxLines = 1)
        }
    }
}

/** Where the modules of a QR go in a square of pixels: whole pixels for each module, and a light frame round them. */
object QrLayout {
    /** The standard asks for 4 light modules round the code. */
    const val QUIET = 4

    /** The side of one module, in whole pixels, when a code of [modules] is drawn in a square of [px]. */
    fun cell(px: Int, modules: Int): Int = (px / (modules + 2 * QUIET)).coerceAtLeast(0)

    /** Where the first module starts, so the code stands in the middle of the square. */
    fun start(px: Int, modules: Int): Int = (px - cell(px, modules) * modules) / 2
}

/** The QR of [text], black on white: drawn as it is also on a right-to-left screen and on the dark theme. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier, side: Dp = 208.dp) {
    val q = remember(text) { runCatching { Qr.encode(text) }.getOrNull() } ?: return
    val desc = stringResource(R.string.mv_out_qr_desc)
    Canvas(modifier.size(side).clip(RoundedCornerShape(12.dp)).background(Color.White).semantics { contentDescription = desc }) {
        val px = minOf(size.width, size.height).toInt()
        val cell = QrLayout.cell(px, q.size)
        val start = QrLayout.start(px, q.size)
        if (cell <= 0) return@Canvas
        val one = Size(cell.toFloat(), cell.toFloat())
        for (y in 0 until q.size) for (x in 0 until q.size) {
            if (q[x, y]) drawRect(Color.Black, Offset((start + x * cell).toFloat(), (start + y * cell).toFloat()), one)
        }
    }
}

/** Where "העברה מטלפון ישן" stands on the new phone. */
sealed interface MoveInStep {
    /** Typing the code; [busy] while the server is asked whose it is. */
    data class Type(val busy: Boolean = false, val problem: MoveProblem? = null) : MoveInStep
    /** "נמצא החשבון של [שם]. N ימי גלישה"; [phoneDays]: ski days already on this phone. [busy] while it moves. */
    data class Found(val name: String?, val days: Int, val phoneDays: Int, val busy: Boolean = false) : MoveInStep
    /** The account is on this phone; [days] wait in its backup. */
    data class Done(val days: Int) : MoveInStep
}

class MoveInActions(
    val back: () -> Unit = {},
    val code: (String) -> Unit = {},
    /** "המשך": asks whose account the code is of. */
    val find: () -> Unit = {},
    /** "העבר לטלפון הזה". */
    val take: () -> Unit = {},
    /** "בטל" on the confirmation: back to the code. */
    val cancel: () -> Unit = {},
    /** "שחזר את ימי הגלישה"; null when the screen cannot open "שחזור מגיבוי" from here. */
    val restore: (() -> Unit)? = null,
    val close: () -> Unit = {},
)

/**
 * "העברה מטלפון ישן" on the new phone (spec 11): the 8 digits, then "נמצא החשבון של [שם]. N ימי גלישה" with "העבר
 * לטלפון הזה" and "בטל", then the way on to "שחזור מגיבוי". [code] holds digits only.
 */
@Composable
fun MoveInScreen(step: MoveInStep, code: String, act: MoveInActions) {
    var lost by rememberSaveable { mutableStateOf(false) }
    Page(
        gap = 16.dp,
        pinned = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                when (step) {
                    is MoveInStep.Type -> {
                        PrimaryButton(
                            stringResource(if (step.busy) R.string.mv_in_checking else R.string.mv_in_go), onClick = act.find,
                            enabled = !step.busy && code.length == MoveCode.DIGITS, arrow = !step.busy,
                        )
                        TextLink(stringResource(R.string.mv_lost), onClick = { lost = true }, color = Ink.Dim)
                    }
                    is MoveInStep.Found -> {
                        PrimaryButton(
                            stringResource(if (step.busy) R.string.mv_taking else R.string.mv_take), onClick = act.take,
                            enabled = !step.busy, arrow = false,
                        )
                        TextLink(stringResource(R.string.mv_cancel), onClick = if (step.busy) ({}) else act.cancel, color = Ink.Dim)
                    }
                    is MoveInStep.Done -> {
                        val restore = act.restore
                        if (restore != null && step.days > 0) {
                            PrimaryButton(stringResource(R.string.mv_done_restore), onClick = restore, arrow = false)
                            TextLink(stringResource(R.string.close), onClick = act.close, color = Ink.Dim)
                        } else {
                            PrimaryButton(stringResource(R.string.close), onClick = act.close, arrow = false)
                        }
                    }
                }
            }
        },
    ) {
        TopBar(stringResource(R.string.acc_from_old), act.back)
        when (step) {
            is MoveInStep.Type -> {
                Txt(stringResource(R.string.mv_in_intro), 14.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 21f)
                CodeField(code, act.code, enabled = !step.busy, onDone = act.find)
                step.problem?.let { Txt(moveProblemText(it), 14.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, weight = 700, line = 21f) }
            }
            is MoveInStep.Found -> {
                val days = pluralStringResource(R.plurals.mv_days, step.days, step.days)
                Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
                    Txt(
                        if (step.name != null) stringResource(R.string.mv_found, step.name, days) else stringResource(R.string.mv_found_noname, days),
                        17f, weight = 800, line = 24f,
                    )
                    Txt(stringResource(R.string.mv_found_note), 14f, color = Ink.Dim, line = 20f)
                }
                if (step.phoneDays > 0) {
                    Txt(
                        pluralStringResource(R.plurals.mv_phone_days, step.phoneDays, step.phoneDays), 14.5f,
                        Modifier.padding(horizontal = 4.dp), weight = 700, line = 21f,
                    )
                }
            }
            is MoveInStep.Done -> {
                Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
                    Txt(stringResource(R.string.mv_done_title), 17f, weight = 800, line = 24f)
                    Txt(stringResource(R.string.mv_done_text), 14.5f, color = Ink.Dim, line = 21f)
                    if (step.days > 0) {
                        Txt(pluralStringResource(R.plurals.mv_days, step.days, step.days), 14.5f, weight = 700, line = 21f)
                        if (act.restore == null) Txt(stringResource(R.string.mv_done_restore_hint), 13f, color = Ink.Dim, line = 19f)
                    }
                }
            }
        }
    }
    if (lost) {
        AskDialog(stringResource(R.string.mv_lost), stringResource(R.string.close), { lost = false }, null, { lost = false }) {
            DialogText(stringResource(R.string.mv_lost_text))
            DialogText(stringResource(R.string.mv_lost_more), dim = true)
        }
    }
}

/** Shows the typed digits as "1234 5678"; the field itself holds the digits only. */
private val GroupedCode = VisualTransformation { text ->
    val half = MoveCode.DIGITS / 2
    TransformedText(
        AnnotatedString(MoveCode.grouped(text.text)),
        object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = if (offset <= half) offset else offset + 1
            override fun transformedToOriginal(offset: Int): Int = if (offset <= half) offset else offset - 1
        },
    )
}

/** The field of the 8 digits: a number keyboard, large digits, left to right. */
@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, enabled: Boolean, onDone: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val hint = stringResource(R.string.mv_in_hint)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BasicTextField(
            value = value,
            onValueChange = { onChange(MoveCode.typed(it)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(shape).background(Ink.Bg).border(1.dp, Ink.LineHi, shape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            enabled = enabled,
            singleLine = true,
            textStyle = inkStyle(30f, 800, spacing = 2f, align = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            visualTransformation = GroupedCode,
            cursorBrush = SolidColor(Ink.Primary),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (value.isEmpty()) Txt(hint, 16f, color = Ink.Dim, maxLines = 1)
                    inner()
                }
            },
        )
    }
}
