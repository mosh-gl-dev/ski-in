package app.skiin.onboard

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.ui.Ink
import app.skiin.ui.LocalBars
import app.skiin.ui.PrimaryButton
import app.skiin.ui.SplashMark
import app.skiin.ui.SplashSky
import app.skiin.ui.Txt

/**
 * The splash screen ("מסך עלייה"): the mark, the name and the promise while the app loads.
 * [progress] is the real share of the load that is done, or null while the load is still short
 * and no bar is shown. [failed] replaces the bar with a message and "נסה שוב".
 * [motion] is false when the phone asks for reduced motion: the cabin then rests mid-line.
 */
@Composable
fun SplashScreen(progress: Float?, failed: Boolean = false, motion: Boolean = true, onRetry: () -> Unit = {}) {
    val bars = LocalBars.current
    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        SplashSky(Modifier.fillMaxSize())
        Column(
            Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = bars.top + 172.dp, bottom = bars.bottom + 60.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SplashMark(if (motion) cabin() else 0f, Modifier.size(208.dp))
            Spacer(Modifier.height(32.dp))
            Txt(stringResource(R.string.app_name), 40f, weight = 900, line = 44f, spacing = -0.4f)
            Spacer(Modifier.height(8.dp))
            Txt(stringResource(R.string.splash_promise), 16f, color = Ink.PrimaryText, weight = 500, line = 24f, align = TextAlign.Center)
            Spacer(Modifier.weight(1f))
            if (failed) {
                Txt(stringResource(R.string.splash_failed), 15f, line = 22f, align = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                PrimaryButton(stringResource(R.string.splash_retry), onRetry, arrow = false)
            } else if (progress != null) {
                val label = stringResource(R.string.splash_loading)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.width(168.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.LineHi).semantics {
                            contentDescription = label
                            progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f)
                        },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp)).background(Ink.Primary),
                        )
                    }
                    Txt(label, 13f, line = 20f)
                }
            }
        }
    }
}

/** The one animation of the screen: the cabin goes up the lift line, again and again. */
@Composable
private fun cabin(): Float {
    val t by rememberInfiniteTransition(label = "splash").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(Rules.SPLASH_CABIN_CYCLE_MS, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "cabin",
    )
    return t
}
