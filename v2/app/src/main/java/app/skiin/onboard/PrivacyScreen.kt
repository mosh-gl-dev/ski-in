package app.skiin.onboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.settings.promiseKm
import app.skiin.ui.Card
import app.skiin.ui.Dot
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RingArt
import app.skiin.ui.StepDots
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/**
 * Step 2 of the first run, and the page "תנאי שימוש ופרטיות" of the settings: when the app records and when not.
 * It is also the prominent disclosure that must come before any location permission, so it is never shortened.
 * With [firstRun] it shows the step dots and "הבנתי, ממשיכים"; opened again it shows "סגור".
 * The one distance in it is [Rules.RECORDING_RANGE_KM]. It is a promise, so in imperial units it is written
 * "62 מייל (100 ק״מ)" and the kilometres stay in sight (spec 11, "יחידות").
 */
@Composable
fun PrivacyScreen(firstRun: Boolean, onBack: () -> Unit, onAccept: () -> Unit, onTerms: () -> Unit) {
    val km = promiseKm(Rules.RECORDING_RANGE_KM)
    Page(
        gap = 16.dp,
        pinned = {
            if (firstRun) {
                StepDots(2, Rules.ONBOARDING_STEPS)
                Spacer(Modifier.height(16.dp))
                PrimaryButton(stringResource(R.string.privacy_accept), onAccept)
            } else {
                PrimaryButton(stringResource(R.string.close), onBack, arrow = false)
            }
        },
    ) {
        TopBar(stringResource(R.string.privacy_bar), onBack)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.privacy_label), 13f, color = Ink.Primary, weight = 700)
            Txt(stringResource(R.string.privacy_title), 28f, Modifier.semantics { heading() }, weight = 900, line = 33.6f, spacing = -0.3f)
        }
        Card(Modifier.fillMaxWidth()) {
            Ring(km)
            Txt(
                stringResource(R.string.privacy_ring_note), 13f,
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
                color = Ink.Dim, line = 19.5f, align = TextAlign.Center,
            )
        }
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 16.dp) {
            Step(
                1, stringResource(R.string.privacy_s1_u, km), stringResource(R.string.privacy_s1_tag),
                stringResource(R.string.privacy_s1_text, Rules.COARSE_CHECK_HOURS), Ink.Chip, Ink.Text,
            )
            Step(
                2, stringResource(R.string.privacy_s2_u, km), stringResource(R.string.privacy_s2_tag),
                stringResource(R.string.privacy_s2_text), Ink.PrimarySoft, Ink.PrimaryText,
            )
            Step(
                3, stringResource(R.string.privacy_s3), stringResource(R.string.privacy_s3_tag),
                stringResource(R.string.privacy_s3_text_u, km), Ink.GoodSoft, Ink.GoodText, live = true,
            )
            Step(
                4, stringResource(R.string.privacy_s4_u, km), stringResource(R.string.privacy_s4_tag),
                stringResource(R.string.privacy_s4_text), Ink.Chip, Ink.Text,
            )
        }
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Promise(Icons.Group, R.string.privacy_p_group)
            Promise(Icons.StopCircle, R.string.privacy_p_stop)
            Promise(Icons.EyeOff, R.string.privacy_p_hide)
            Promise(Icons.Bars, R.string.privacy_p_count)
            Promise(Icons.Pencil, R.string.privacy_p_improve)
        }
        TextLink(stringResource(R.string.privacy_terms), onTerms, underline = true)
    }
}

/** The ring diagram with its labels. The picture scales with the width, and the labels move with it. */
@Composable
private fun Ring(km: String) {
    val says = stringResource(R.string.privacy_ring_says_u, km)
    BoxWithConstraints(Modifier.fillMaxWidth().height(190.dp).clearAndSetSemantics { contentDescription = says }) {
        val s = maxOf(maxWidth / 356.dp, 1f)
        fun y(design: Float): Dp = (95f + (design - 95f) * s).dp
        RingArt(Modifier.fillMaxSize())
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = y(14f)).height(26.dp).clip(RoundedCornerShape(13.dp))
                .background(Ink.Bg).border(1.dp, Ink.Good, RoundedCornerShape(13.dp)).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(km, 13f, weight = 800) }
        Row(
            Modifier.align(Alignment.TopCenter).offset(y = y(130f)),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(Ink.Good, 8.dp)
            Txt(stringResource(R.string.privacy_ring_in), 13f, color = Ink.GoodText, weight = 700)
        }
        for (side in listOf(Alignment.TopStart, Alignment.TopEnd)) {
            Column(
                Modifier.align(side).offset(y = y(74f)).width(104.dp * minOf(s, 1.5f)),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LineIcon(Icons.Moon, 22.dp, Ink.PrimaryText)
                Txt(stringResource(R.string.privacy_ring_out), 13f, color = Ink.PrimaryText, weight = 700)
            }
        }
    }
}

@Composable
private fun Step(n: Int, title: String, tag: String, text: String, tagBg: Color, tagFg: Color, live: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (live) Ink.GoodSoft else Ink.SurfaceHi),
            contentAlignment = Alignment.Center,
        ) { Txt(n.toString(), 13.5f, color = if (live) Ink.GoodText else Ink.Text, weight = 800) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(title, 14.5f, Modifier.weight(1f), weight = 700)
                Tag(tag, tagBg, tagFg, height = 24.dp, textSize = 12f, lead = if (live) ({ Dot(Ink.Good, 7.dp) }) else null)
            }
            Txt(text, 13.5f, color = Ink.Dim, line = 20.25f)
        }
    }
}

@Composable
private fun Promise(icon: IconDef, text: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        LineIcon(icon, 20.dp, Ink.Good)
        Txt(stringResource(text), 14f, Modifier.weight(1f), line = 21f)
    }
}
