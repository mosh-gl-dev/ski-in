package app.skiin.sitelist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.skiin.R
import app.skiin.core.globe.GlobeRules
import app.skiin.core.sites.Site
import app.skiin.core.sites.SiteListRules
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.sites.SiteCounts
import app.skiin.sites.SiteText
import app.skiin.ui.Card
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LocalBars
import app.skiin.ui.RoundButton
import app.skiin.ui.RowLine
import app.skiin.ui.SkiInTheme
import app.skiin.ui.Tag
import app.skiin.ui.TextInput
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** Where "רשימת אתרים" was opened from: it decides what a tap on a site does (spec 07, "כניסה ויציאה"). */
enum class SiteListFrom {
    /** "עוד", tile "מידע על אתרים": a site opens "מידע על אתר". */
    More,

    /** The home screen far from a site, tile "מידע על אתרים": a site opens "מידע על אתר". */
    Home,

    /** The globe's "חיפוש אתר": a site returns to the globe, turned to it with its card open. */
    Globe,

    /** "תכנון טיול", link "החלף אתר" ("מצב בחירה"): a site returns to the planner with it. */
    Pick,
}

/** What the list shows. [sites] is null until the catalogue is read. */
class SiteListView(
    val sites: List<Site>?,
    /** The marked chip ("תמיד אחת מסומנת"). */
    val country: String,
    /** Every country of the catalogue, for the chip "עוד". */
    val countries: List<String>,
    /** The sites of [country], in the list's order. */
    val rows: List<Int>,
    /** "גולשי סקי-אין באתר עכשיו" of the sites of [country]. */
    val counts: SiteCounts.Now,
    val nowMs: Long,
)

/** What the list can ask for. */
class SiteListActions(
    val back: () -> Unit = {},
    /** A chip, or a country of "עוד". */
    val country: (String) -> Unit = {},
    /** The search over every country: indices into the sites, best first. */
    val find: (String) -> List<Int> = { emptyList() },
    /** A tap on a site row: its catalogue id. */
    val pick: (String) -> Unit = {},
)

/** A small magnifier, drawn like the icons of [Icons]. */
private val SearchIcon = IconDef("M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13zM15.3 15.3L20 20")

/**
 * "רשימת אתרים" (spec 07): a search over every country, the chip of one country and its sites. Works from the
 * catalogue on the phone, with no position and no permission; only the counters come from the server.
 */
@Composable
fun SiteListScreen(view: SiteListView, act: SiteListActions) {
    val bars = LocalBars.current
    var query by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val sites = view.sites
    // "החיפוש מתחיל מ-2 תווים": one character leaves the country's list as it is
    val searching = query.trim().length >= GlobeRules.SEARCH_MIN
    val found = remember(query, sites) { if (searching && sites != null) act.find(query) else emptyList() }
    val list = if (searching) found else view.rows
    // a new country or a new search starts at the top; coming back from a site's page keeps the place
    val scroll = rememberLazyListState()
    val shownKey = if (searching) "q:" + query.trim() else "c:" + view.country
    var lastKey by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(shownKey) {
        if (lastKey.isNotEmpty() && lastKey != shownKey) scroll.scrollToItem(0)
        lastKey = shownKey
    }

    Column(Modifier.fillMaxSize().background(Ink.Bg).padding(top = bars.top + 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TopBar(stringResource(R.string.sites_title), act.back)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextInput(query, { query = it }, stringResource(R.string.sites_search_hint), maxLength = SiteListRules.SEARCH_MAX)
                    if (query.isEmpty()) LineIcon(SearchIcon, 20.dp, Ink.Dim, Modifier.align(Alignment.CenterEnd).padding(end = 14.dp))
                }
                // "מוחק את הטקסט ומחזיר את רשימת המדינה שנבחרה"
                if (query.isNotEmpty()) RoundButton(Icons.Close, stringResource(R.string.sites_search_clear), { query = "" }, iconSize = 20.dp)
            }
            // "חיפוש פעיל: שבבי המדינה מוסתרים והתוצאות מגיעות מכל המדינות"
            if (!searching) Chips(view.country) { if (it == null) choosing = true else act.country(it) }
            if (view.counts.offline) Txt(stringResource(R.string.sites_offline), 13f, color = Ink.Dim)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = scroll,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bars.bottom + 16.dp),
        ) {
            if (sites != null && searching && found.isEmpty()) {
                item("none") { NoneFound(query.trim()) }
            }
            if (sites != null) {
                items(list, key = { it }) { i ->
                    val s = sites[i]
                    Column {
                        SiteRow(s, if (view.counts.offline) 0 else view.counts.of(s.id, view.nowMs)) { act.pick(s.id) }
                        RowLine()
                    }
                }
            }
        }
    }
    if (choosing) {
        Countries(view.countries, view.country, onPick = {
            choosing = false
            act.country(it)
        }, onClose = { choosing = false })
    }
}

/**
 * The country chips: the spec's four, the marked one first when it came from "עוד" and is not one of them, and
 * "עוד" itself ([onPick] with null).
 */
@Composable
private fun Chips(country: String, onPick: (String?) -> Unit) {
    val shown = if (country in SiteListRules.CHIPS) SiteListRules.CHIPS else listOf(country) + SiteListRules.CHIPS
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (cc in shown) CountryChip(SiteText.country(cc), cc == country) { onPick(cc) }
        CountryChip(stringResource(R.string.sites_more_countries), false) { onPick(null) }
    }
}

/** One chip: outlined, filled when it is the marked one; padded so a long country name keeps clear of its edge. */
@Composable
private fun CountryChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier.height(44.dp).clip(shape).background(if (selected) Ink.PrimarySoft else Ink.SurfaceHi)
            .border(1.dp, if (selected) Ink.Primary else Ink.LineHi, shape)
            .clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 13.5f, color = if (selected) Ink.PrimaryText else Ink.Text, weight = 700, maxLines = 1) }
}

/** "שורת אתר: שם, מדינה ואזור, ק״מ מסלולים, גובה פסגה", and the counter's tag when there is one. */
@Composable
private fun SiteRow(s: Site, now: Int, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(SiteText.title(s), 16f, Modifier.weight(1f), weight = 700, maxLines = 1)
            LineIcon(Icons.Chevron, 18.dp, Ink.Dim)
        }
        // the catalogue has no region yet: the country alone ("החלק החסר מושמט מהשורה")
        val where = listOfNotNull(SiteText.latin(s), SiteText.country(s).ifEmpty { null })
        if (where.isNotEmpty()) Txt(where.joinToString(" · "), 13f, color = Ink.Dim, maxLines = 1)
        // in the chosen units ("יחידות", spec 11). Whole kilometres, and a site under one still shows 1 (spec 07)
        val units = rememberUnitText()
        val facts = buildList {
            if (s.km > 0) add(stringResource(R.string.sites_km_u, units.text(Units.km(maxOf(s.km, 1.0) * 1000.0, units.sys))))
            if (s.top > 0) add(stringResource(R.string.sites_top_u, units.text(Units.height(s.top.toDouble(), units.sys))))
        }
        if (facts.isNotEmpty()) Txt(facts.joinToString(" · "), 13.5f, weight = 500, maxLines = 1)
        if (now > 0) {
            Tag(pluralStringResource(R.plurals.sites_now, now, now), Ink.GoodSoft, Ink.GoodText, Modifier.padding(top = 4.dp))
        }
    }
}

/** "המסך מציג 'לא מצאנו אתר בשם הזה' ואת הטקסט שהוקלד. אין הצעה אוטומטית להוסיף אתר." */
@Composable
private fun NoneFound(typed: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(stringResource(R.string.sites_none), 17f, weight = 700, align = TextAlign.Center)
        Txt(stringResource(R.string.sites_none_typed, typed), 14f, color = Ink.Dim, align = TextAlign.Center)
    }
}

/** "פותח רשימת כל המדינות שבקטלוג. בחירה מסמנת מדינה וסוגרת." In Hebrew alphabetical order. */
@Composable
private fun Countries(codes: List<String>, marked: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    val sorted = remember(codes) {
        val c = java.text.Collator.getInstance(java.util.Locale("he"))
        codes.map { it to SiteText.country(it) }.sortedWith { a, b -> c.compare(a.second, b.second) }
    }
    Dialog(onDismissRequest = onClose) {
        SkiInTheme {
            Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(vertical = 12.dp)) {
                Row(Modifier.padding(start = 20.dp, end = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(stringResource(R.string.sites_countries_title), 19f, Modifier.weight(1f), weight = 800)
                    RoundButton(Icons.Close, stringResource(R.string.sites_close), onClose, iconSize = 20.dp)
                }
                LazyColumn(Modifier.heightIn(max = 460.dp)) {
                    items(sorted, key = { it.first }) { (cc, name) ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.RadioButton) { onPick(cc) }
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Txt(name, 15.5f, Modifier.weight(1f), weight = if (cc == marked) 800 else 500,
                                color = if (cc == marked) Ink.PrimaryText else Ink.Text, maxLines = 1)
                            if (cc == marked) LineIcon(Icons.Check, 20.dp, Ink.Primary)
                        }
                    }
                }
            }
        }
    }
}
