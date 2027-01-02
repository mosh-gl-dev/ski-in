package app.skiin.onboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.ui.Card
import app.skiin.ui.IconBubble
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.StepDots
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import app.skiin.ui.WelcomeArt

/**
 * Step 1 of the first run: what the app does, in four fixed lines. Nothing is asked and nothing is read here.
 * [onHaveAccount]: the link "יש לי כבר חשבון" (spec 11, "החשבון שלי") under the button; not shown without it.
 */
@Composable
fun WelcomeScreen(onHaveAccount: (() -> Unit)? = null, onNext: () -> Unit) {
    Page(
        gap = 20.dp,
        pinned = {
            StepDots(1, Rules.ONBOARDING_STEPS)
            Spacer(Modifier.height(20.dp))
            PrimaryButton(stringResource(R.string.welcome_next), onNext)
            if (onHaveAccount != null) TextLink(stringResource(R.string.w7_have_account), onHaveAccount, color = Ink.Dim)
        },
    ) {
        Card(Modifier.fillMaxWidth().height(294.dp), radius = 26.dp, bg = Ink.SkyTop) { WelcomeArt(Modifier.fillMaxSize()) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt(stringResource(R.string.welcome_title), 30f, Modifier.semantics { heading() }, weight = 900, line = 34.5f, spacing = -0.3f)
            Txt(stringResource(R.string.welcome_sub), 15f, color = Ink.Dim, line = 22.5f)
        }
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Benefit(Icons.MountainRun, R.string.welcome_map, R.string.welcome_map_sub)
            Benefit(Icons.Group, R.string.welcome_group, R.string.welcome_group_sub)
            Benefit(Icons.History, R.string.welcome_days, R.string.welcome_days_sub)
            Benefit(Icons.Route, R.string.welcome_nav, R.string.welcome_nav_sub)
        }
    }
}

@Composable
private fun Benefit(icon: IconDef, title: Int, sub: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBubble(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Txt(stringResource(title), 16f, weight = 700, line = 21.6f)
            Txt(stringResource(sub), 13f, color = Ink.Dim, line = 18.85f)
        }
    }
}
