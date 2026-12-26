package app.skiin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.skiin.R

/** How much of the top and the bottom of the window the system bars cover. The shell provides it; a test may fake it. */
data class Bars(val top: Dp = 0.dp, val bottom: Dp = 0.dp)

val LocalBars = compositionLocalOf { Bars() }

/**
 * The frame of every designed screen: a scrolling body, and under it what must stay in view
 * ([pinned]: the step dots and the button) or the tab bar ([tabs]).
 */
@Composable
fun Page(
    gap: Dp = 12.dp,
    /** How far the pinned part stands from the bottom of the screen, system bar included. */
    pinnedBottom: Dp = 24.dp,
    pinned: (@Composable ColumnScope.() -> Unit)? = null,
    tabs: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val bars = LocalBars.current
    Column(Modifier.fillMaxSize().background(Ink.Bg)) {
        Column(
            // the status bar stays clear: the page scrolls below it, not under its clock and icons
            Modifier.padding(top = bars.top).weight(1f).fillMaxWidth().clipToBounds().verticalScroll(rememberScrollState())
                // with nothing below the page, its end must clear the system navigation bar
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp + if (pinned == null && tabs == null) bars.bottom else 0.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = body,
        )
        if (pinned != null) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = maxOf(pinnedBottom, bars.bottom + 8.dp)),
                content = pinned,
            )
        }
        tabs?.invoke()
    }
}

/** The top row of an inner screen: back, and the name of the screen. */
@Composable
fun TopBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, backIcon: Dp = 24.dp) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(Icons.Back, stringResource(R.string.back), onBack, iconSize = backIcon)
        Txt(title, 20f, Modifier.weight(1f).semantics { heading() }, weight = 800)
    }
}

/** The top row of a tab: a big name, and optionally the mark before it and a button at the far end. */
@Composable
fun TabHeader(title: String, mark: Boolean = false, end: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (mark) {
            LogoMark(34.dp)
            Spacer(Modifier.width(10.dp))
        }
        Txt(title, 22f, Modifier.weight(1f).semantics { heading() }, weight = 900, spacing = -0.2f)
        end?.invoke()
    }
}

/** A surface with a hairline round it. Every card, tile and list group is one of these. */
@Composable
fun Card(
    modifier: Modifier = Modifier, radius: Dp = 18.dp, bg: Color = Ink.Surface, line: Color = Ink.Line,
    onClick: (() -> Unit)? = null, pad: PaddingValues = PaddingValues(0.dp),
    gap: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier.clip(shape).background(bg).border(1.dp, line, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(1.dp) // the hairline takes room, as on the design canvas
            .padding(pad),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

/** A named group of rows on a settings-like screen. */
@Composable
fun RowGroup(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(title, 13f, Modifier.padding(horizontal = 4.dp).semantics { heading() }, color = Ink.Dim, weight = 700, line = 20f)
        Card(Modifier.fillMaxWidth(), content = content)
    }
}

/** The hairline between two rows of a group. */
@Composable
fun RowLine() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
}

/** A row with a title, an optional explanation under it and something at its end (a switch, a button). */
@Composable
fun InfoRow(
    title: String, modifier: Modifier = Modifier, sub: String? = null, subColor: Color = Ink.Dim, subWeight: Int = 400,
    bold: Boolean = false, enabled: Boolean = true, lead: (@Composable () -> Unit)? = null,
    below: (@Composable ColumnScope.() -> Unit)? = null, end: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = if (sub == null) 56.dp else 64.dp)
            .padding(horizontal = 16.dp, vertical = if (sub == null) 6.dp else 12.dp).alpha(if (enabled) 1f else .45f),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lead?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, 15f, weight = if (bold) 700 else 500, line = 20f)
            if (sub != null) Txt(sub, 12.5f, color = subColor, weight = subWeight, line = 18f)
            below?.invoke(this)
        }
        end?.invoke()
    }
}

/** A row that carries a switch. */
@Composable
fun SwitchRow(
    title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, sub: String? = null,
    subColor: Color = Ink.Dim, subWeight: Int = 400, warn: Boolean = false, enabled: Boolean = true,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    InfoRow(title, modifier, sub, subColor, subWeight, enabled = enabled, below = below) {
        SkiSwitch(checked, onChange, title, warn = warn, enabled = enabled)
    }
}

/** A row that opens something: a title, an optional current value or tag, and a chevron. */
@Composable
fun LinkRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, value: String? = null, enabled: Boolean = true,
    sub: String? = null, chevron: Boolean = true, tag: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp).alpha(if (enabled) 1f else .45f),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, 15f, weight = 500, line = 20f)
            if (sub != null) Txt(sub, 12.5f, color = Ink.Dim, line = 18f)
        }
        tag?.invoke()
        if (value != null) Txt(value, 14f, color = Ink.Dim, maxLines = 1)
        if (chevron) LineIcon(Icons.Chevron, 18.dp, Ink.Dim)
    }
}

/** A big number over a small name: the figures of a day or a holiday. */
@Composable
fun Figure(value: String, name: String, modifier: Modifier = Modifier, size: Float = 26f) {
    Column(modifier) {
        Txt(value, size, weight = 900, line = size * 1.1f, maxLines = 1)
        Txt(name, 12.5f, color = Ink.Dim, maxLines = 1)
    }
}

/** The five tabs of the app, in the order of the design. */
enum class Tab(val icon: IconDef, val label: Int) {
    Home(Icons.Mountain, R.string.tab_home),
    Holidays(Icons.History, R.string.tab_holidays),
    Stats(Icons.Bars, R.string.tab_stats),
    Partners(Icons.Star, R.string.tab_partners),
    More(Icons.Dots, R.string.tab_more),
}

/** The tab bar at the bottom of the five main screens. */
@Composable
fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val bars = LocalBars.current
    Column(Modifier.fillMaxWidth().background(Ink.NavBar)) {
        RowLine()
        Row(Modifier.fillMaxWidth().height(67.dp).padding(horizontal = 4.dp)) {
            for (tab in Tab.entries) {
                val on = tab == selected
                val color = if (on) Ink.Primary else if (tab == Tab.Partners) Ink.Amber else Ink.Dim
                Column(
                    Modifier.weight(1f).fillMaxSize().clickable(role = Role.Tab) { onSelect(tab) },
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.width(52.dp).height(30.dp).clip(RoundedCornerShape(15.dp))
                            .background(if (on) Ink.PrimarySoft else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) { LineIcon(tab.icon, 22.dp, color) }
                    Txt(stringResource(tab.label), 11.5f, color = color, weight = if (on || tab == Tab.Partners) 700 else 500, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(bars.bottom))
    }
}
