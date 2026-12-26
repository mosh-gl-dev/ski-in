package app.skiin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.skiin.R

/** The wide blue button that moves a flow forward. Grey and dead when [enabled] is false. */
@Composable
fun PrimaryButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    height: Dp = 60.dp, textSize: Float = 19f, arrow: Boolean = true,
) {
    val fg = if (enabled) Ink.OnPrimary else Ink.Dim
    Row(
        modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(20.dp))
            .background(if (enabled) Ink.Primary else Ink.Chip)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(text, textSize, color = fg, weight = 900)
        if (arrow) LineIcon(Icons.Forward, 22.dp, fg)
    }
}

/** The biggest button of a home screen: an icon and a name on one side, a round arrow on the other. */
@Composable
fun HeroButton(icon: IconDef, text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(20.dp)).background(Ink.Primary)
            .clickable(role = Role.Button, onClick = onClick).padding(start = 20.dp, end = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            LineIcon(icon, 28.dp, Ink.OnPrimary)
            Txt(text, 22f, color = Ink.OnPrimary, weight = 900)
        }
        Box(Modifier.size(44.dp).clip(CircleShape).background(Ink.OnPrimary), contentAlignment = Alignment.Center) {
            LineIcon(Icons.Forward, 22.dp, Ink.Primary)
        }
    }
}

/** A round outlined button holding one icon: back, my figure. [label] is what a screen reader says. */
@Composable
fun RoundButton(icon: IconDef, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, iconSize: Dp = 24.dp) {
    Box(
        modifier.size(44.dp).clip(CircleShape).background(Ink.Surface).border(1.dp, Ink.LineHi, CircleShape)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { LineIcon(icon, iconSize, Ink.Text) }
}

/** A small pill button inside a row: stop, continue. */
@Composable
fun PillButton(text: String, bg: Color, fg: Color, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp, pad: Dp = 20.dp) {
    Box(
        modifier.height(height).clip(RoundedCornerShape(height / 2)).background(bg)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = pad),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 14.5f, color = fg, weight = 700) }
}

/** A line of text that is a link. The touch area is 44 high. */
@Composable
fun TextLink(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.Primary, underline: Boolean = false,
) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 14f, color = color, weight = 500, underline = underline, align = TextAlign.Center) }
}

/** An icon in a round coloured field. */
@Composable
fun IconBubble(
    icon: IconDef, modifier: Modifier = Modifier, size: Dp = 44.dp, iconSize: Dp = 24.dp,
    bg: Color = Ink.PrimarySoft, tint: Color = Ink.Primary,
) {
    Box(modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        LineIcon(icon, iconSize, tint)
    }
}

/** A small label with a state in it: approved, now, waiting, recording. */
@Composable
fun Tag(
    text: String, bg: Color, fg: Color, modifier: Modifier = Modifier, height: Dp = 26.dp, textSize: Float = 12.5f,
    lead: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.height(height).clip(RoundedCornerShape(height / 2)).background(bg)
            .padding(start = if (lead != null) 8.dp else 10.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lead?.invoke()
        Txt(text, textSize, color = fg, weight = 700, maxLines = 1)
    }
}

/** A filled dot. */
@Composable
fun Dot(color: Color, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** The step indicator of the first-run flow: the current step is the wide one. */
@Composable
fun StepDots(step: Int, of: Int, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.step_of, step, of)
    Row(
        modifier.fillMaxWidth().height(8.dp).semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        for (i in 1..of) {
            Box(
                Modifier.width(if (i == step) 24.dp else 8.dp).height(8.dp).clip(RoundedCornerShape(4.dp))
                    .background(if (i == step) Ink.Primary else Ink.LineHi),
            )
        }
    }
}

/** The switch of the design. [warn] paints the on state in the warning colour (hide me). */
@Composable
fun SkiSwitch(
    checked: Boolean, onChange: (Boolean) -> Unit, label: String, modifier: Modifier = Modifier,
    warn: Boolean = false, enabled: Boolean = true,
) {
    val track = when {
        !checked -> Ink.Chip
        warn -> Ink.Warn
        else -> Ink.Primary
    }
    val knob = when {
        !checked -> Ink.Dim
        warn -> Ink.OnWarn
        else -> Ink.OnPrimary
    }
    Box(
        modifier.width(52.dp).height(44.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.width(52.dp).height(32.dp).clip(RoundedCornerShape(16.dp)).background(track.copy(alpha = if (enabled) 1f else .5f)),
            contentAlignment = Alignment.CenterStart,
        ) {
            Dot(knob, 24.dp, Modifier.padding(start = if (checked) 24.dp else 4.dp))
        }
    }
}

/** One of the language buttons: outlined, filled when it is the chosen one. */
@Composable
fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier.height(44.dp).clip(shape).background(if (selected) Ink.PrimarySoft else Ink.SurfaceHi)
            .border(1.dp, if (selected) Ink.Primary else Ink.LineHi, shape)
            .clickable(role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 13.5f, color = if (selected) Ink.PrimaryText else Ink.Text, weight = 700, maxLines = 1) }
}

/** A one-line text field of the design: [hint] shows while it is empty. */
@Composable
fun TextInput(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, maxLength: Int = 40,
    ltr: Boolean = false,
) {
    val shape = RoundedCornerShape(14.dp)
    androidx.compose.foundation.text.BasicTextField(
        value, { onChange(it.replace("\n", "").take(maxLength)) },
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(Ink.Bg).border(1.dp, Ink.LineHi, shape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        singleLine = true,
        textStyle = inkStyle(16f, 500, align = if (ltr) TextAlign.Left else TextAlign.Start),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Ink.Primary),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Txt(hint, 15f, color = Ink.Dim, maxLines = 1)
                inner()
            }
        },
    )
}
