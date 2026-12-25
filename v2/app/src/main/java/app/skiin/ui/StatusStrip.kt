package app.skiin.ui

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/** What the status strip is saying: all is well and recording, nothing is happening, or something needs the user. */
enum class StripTone { Recording, Calm, Warning }

/**
 * The status strip of the home screens. Everything it shows is given to it, so it never decides anything.
 * [action] is the small button inside it (stop, continue); [onClick] is a tap on the strip itself.
 */
class StripState(
    val tone: StripTone,
    val text: AnnotatedString,
    val action: String? = null,
    val onAction: () -> Unit = {},
    val onClick: (() -> Unit)? = null,
)

@Composable
fun StatusStrip(state: StripState, modifier: Modifier = Modifier) {
    val bg = when (state.tone) {
        StripTone.Recording -> Ink.GoodSoft
        StripTone.Calm -> Ink.SurfaceHi
        StripTone.Warning -> Ink.AmberSoft
    }
    val fg = when (state.tone) {
        StripTone.Recording -> Ink.GoodText
        StripTone.Calm -> Ink.Dim
        StripTone.Warning -> Ink.Warn
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp)).background(bg)
            .then(if (state.onClick != null) Modifier.clickable(role = Role.Button, onClick = state.onClick) else Modifier)
            .padding(start = 14.dp, end = if (state.action != null) 5.dp else 14.dp, top = 5.dp, bottom = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state.tone) {
            StripTone.Recording -> PulseDot()
            StripTone.Calm -> Box(Modifier.size(10.dp).border(2.dp, Ink.Dim, CircleShape))
            StripTone.Warning -> Dot(Ink.Warn, 10.dp)
        }
        Txt(state.text, 13.5f, Modifier.weight(1f), color = fg, weight = 500)
        if (state.action != null) {
            val stop = state.tone == StripTone.Recording
            PillButton(
                state.action, if (stop) Ink.BadSoft else Ink.PrimarySoft, if (stop) Ink.Bad else Ink.PrimaryText,
                state.onAction, height = 30.dp, pad = 14.dp,
            )
        }
    }
}

/** The green dot of a live recording, with a ring that grows out of it and fades. */
@Composable
private fun PulseDot() {
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1800, easing = LinearOutSlowInEasing), RepeatMode.Restart), label = "pulse",
    )
    Box(Modifier.size(10.dp)) {
        Dot(
            Ink.Good, 10.dp,
            Modifier.graphicsLayer {
                val s = 1f + 1.6f * pulse
                scaleX = s
                scaleY = s
                alpha = .55f * (1f - pulse)
            },
        )
        Dot(Ink.Good, 10.dp)
    }
}
