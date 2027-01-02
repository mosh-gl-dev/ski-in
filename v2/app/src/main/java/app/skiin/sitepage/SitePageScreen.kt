package app.skiin.sitepage

import app.skiin.community.SitePhotosPart
import app.skiin.core.planner.SitePhoto
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sites.PisteSplit
import app.skiin.core.sites.Site
import app.skiin.sites.SiteText
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.ChoiceChip
import app.skiin.ui.DialogText
import app.skiin.ui.Dot
import app.skiin.ui.Face
import app.skiin.ui.FaceColors
import app.skiin.ui.Figure
import app.skiin.ui.IconBubble
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.ResortArt
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** What the page of one site shows. [site] is null while the catalogue is read, or for an id it does not know. */
class SitePageView(
    val site: Site?,
    /** The approved photos of the site (spec 07). */
    val photos: List<SitePhoto> = emptyList(),
    /** "גלשת כאן N ימים" (not in spec 07: the globe's card has it, and the page keeps it), 0 for none. */
    val days: Int,
    /** The latest holiday with a ski day here, for that row. */
    val trip: String?,
    /** "המפה במכשיר": "פתח את המפה" opens it. */
    val mapOnDevice: Boolean,
    /** "גולשי סקי-אין באתר עכשיו", 0 when it is not shown (0, too old, no reception). */
    val now: Int,
    val community: SiteCommunity,
    /** The site's country pack when its map is not on the phone: "פתח את המפה" asks to download it. */
    val offer: app.skiin.packs.PackOffer? = null,
    /** The community parts: grey while the first answer comes, and why a copy (or nothing) is shown. */
    val loading: Boolean = false,
    val problem: app.skiin.community.LoadProblem? = null,
    /** How old the copy shown is, when it is the copy kept ("עודכן לפני [זמן]"). */
    val copyAgeMs: Long? = null,
    /** The site's weather (the label under the title), null when there is none. */
    val forecast: app.skiin.core.weather.Forecast? = null,
    val nowMs: Long = 0L,
    /** The part the page opens scrolled to ("rent" from the planner's "לרשימה"). */
    val part: String? = null,
    /** The chosen units ("יחידות", spec 11): the piste length and the altitudes are written in them. */
    val units: app.skiin.core.units.UnitSystem = app.skiin.core.units.UnitSystem.Metric,
    /** The site's day pass, null when the admin entered no price. */
    val pass: SitePass? = null,
    /** This phone sent an item (or holds one to send): the link to "התרומות שלי" shows. */
    val mine: Boolean = false,
    /** "המסלולים לפי צבע": the site's pistes by colour, null when there is no split (the bar is then not shown). */
    val split: PisteSplit? = null,
)

/** What the page can ask for. */
class SitePageActions(
    val back: () -> Unit = {},
    /** "הוסף תמונה". */
    val addPhoto: () -> Unit = {},
    /** "פתח את המפה" of a site whose map is on the phone. */
    val openMap: () -> Unit = {},
    /** "תכנן טיול לכאן". */
    val plan: () -> Unit = {},
    /** "הצג על הגלובוס": the globe, turned to this site with its card open. */
    val showOnGlobe: () -> Unit = {},
    val openTrip: (String) -> Unit = {},
    /** "הוספת מידע" with the kind marked. */
    val add: (SiteSectionKind) -> Unit = {},
    /**
     * "פתח את המפה" of a site whose map is not on the phone but is in a country pack (spec 07: "אם המפה לא הורדה,
     * פותח את שאלת ההורדה"): the site's id.
     */
    val onDownload: (String) -> Unit = {},
    /** "נסה שוב" when the community could not be loaded and no copy is kept. */
    val retry: () -> Unit = {},
    /** "התרומות שלי". */
    val myItems: () -> Unit = {},
    /** "דווח על פריט שגוי", sent: the item's id and what is wrong with it. */
    val report: (String, ReportReason) -> Unit = { _, _ -> },
)

/**
 * "מידע על אתר" (spec 07): the site's name and numbers from the catalogue, the counter, the way to its map and to
 * the planner, and the four parts of what skiers added. It reads no position.
 */
@Composable
fun SitePageScreen(view: SitePageView, act: SitePageActions) {
    Page(gap = 14.dp) {
        TopBar(stringResource(R.string.site_page_title), act.back)
        val s = view.site ?: return@Page
        Header(s)
        app.skiin.weather.WeatherCard(view.forecast, view.nowMs, units = view.units)
        if (view.days > 0) Days(view.days, view.trip, act.openTrip)
        if (view.mapOnDevice) {
            Txt(stringResource(R.string.site_page_map_on_phone), 13f, color = Ink.Good)
            PrimaryButton(stringResource(R.string.site_page_open_map), act.openMap, height = 56.dp, textSize = 17f)
        } else if (view.offer != null) {
            // spec 07: "אם המפה לא הורדה, פותח את שאלת ההורדה"
            val o = view.offer
            Txt(stringResource(R.string.site_page_map_download, SiteText.country(o.cc), app.skiin.packs.PackText.mb(o.bytes)), 13f, color = Ink.Dim)
            PrimaryButton(stringResource(R.string.site_page_open_map), { act.onDownload(s.id) }, height = 56.dp, textSize = 17f)
        } else {
            Txt(stringResource(R.string.site_page_map_not_ready), 14f, color = Ink.Dim)
        }
        OutlineButton(stringResource(R.string.site_page_plan), act.plan)
        TextLink(stringResource(R.string.site_page_globe), act.showOnGlobe)
        if (view.now > 0) NowCard(view.now, s.id)
        Numbers(s, view.units)
        view.pass?.let { PassCard(it) }
        // "אם אין חלוקה כלל, הפס והמקרא לא מוצגים"
        PisteBar(view.split)
        val name = SiteText.title(s)
        val toName = stringResource(if (SitePageRules.hebrew(name)) R.string.site_page_to_he else R.string.site_page_to_latin, name)
        CommunityParts(view, toName, act)
        // not in the spec (its entries are on the partner screens): who sent something from this phone gets here too
        if (view.mine) TextLink(stringResource(R.string.site_page_mine), act.myItems)
    }
}

/**
 * The day pass of the site, as the admin entered it in "מחירי סקי-פס" (spec 11: a change there shows here after the
 * page is opened again). A price that was not entered has no row.
 */
@Composable
private fun PassCard(p: SitePass) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.site_page_pass), 17f, Modifier.weight(1f).semantics { heading() }, weight = 800)
            if (p.season.isNotEmpty()) Txt(stringResource(R.string.site_page_pass_season, p.season), 12.5f, color = Ink.Dim, maxLines = 1)
        }
        p.adult?.let { PassRow(stringResource(R.string.site_page_pass_adult), it) }
        p.child?.let { PassRow(stringResource(R.string.site_page_pass_child), it) }
    }
}

@Composable
private fun PassRow(who: String, price: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(who, 15f, Modifier.weight(1f))
        Txt(price, 15f, weight = 700, maxLines = 1)
    }
}

/** "איור ההר, שם האתר, מדינה ואזור". */
@Composable
private fun Header(s: Site) {
    Card(Modifier.fillMaxWidth(), radius = 22.dp) {
        ResortArt(Modifier.fillMaxWidth().height(120.dp))
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(SiteText.title(s), 24f, Modifier.semantics { heading() }, weight = 900)
            SiteText.latin(s)?.let { Txt(it, 14f, color = Ink.Dim, maxLines = 1) }
            // the catalogue has no region yet: the country alone
            val where = SiteText.country(s)
            if (where.isNotEmpty()) Txt(where, 14f, color = Ink.Dim, maxLines = 1)
        }
    }
}

/** "גלשת כאן N ימים", opening the latest holiday here, as on the globe's card. */
@Composable
private fun Days(days: Int, trip: String?, open: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.SurfaceHi)
            .then(if (trip != null) Modifier.clickable(role = Role.Button) { open(trip) } else Modifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBubble(Icons.History, size = 36.dp, iconSize = 20.dp, bg = Ink.AmberSoft, tint = Ink.Amber)
        Txt(pluralStringResource(R.plurals.globe_days, days, days), 15f, Modifier.weight(1f), weight = 700)
        if (trip != null) LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
    }
}

/** A wide outlined button, second to the blue one. */
@Composable
private fun OutlineButton(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier.fillMaxWidth().height(52.dp).clip(shape).border(1.dp, Ink.LineHi, shape).background(Ink.Surface)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 16f, weight = 800) }
}

/** The figures' colours: a made-up illustration ("הן לא הדמויות האמיתיות של הגולשים"), never a person's own. */
private val jackets = listOf(Ink.Primary, Ink.FriendViolet, Ink.FriendGreen, Ink.Amber, Ink.PisteRed, Ink.FriendPink)
private val skins = listOf(Ink.SkinLight, Ink.SkinMid, Ink.SkinDark)
private val helmets = listOf(Ink.SnowLight, Ink.PisteBlackCore, Ink.Lift, Ink.FriendPink, Ink.PisteBlue)

/** Figure [k]'s colours: the same for the same site every time, so they do not change with each refresh. */
private fun faceOf(siteId: String, k: Int): FaceColors {
    var h = siteId.hashCode() * 31 + k * 7919
    fun pick(n: Int): Int { h = h * 1103515245 + 12345; return ((h ushr 16) and 0x7fff) % n }
    return FaceColors(jackets[pick(jackets.size)], helmets[pick(helmets.size)], skins[pick(skins.size)], Color(0xFF1B2333))
}

/** "כרטיס 'N גולשי סקי-אין באתר עכשיו'": up to 8 figures and "+N", and the note on who is counted. */
@Composable
private fun NowCard(now: Int, siteId: String) {
    Card(Modifier.fillMaxWidth(), bg = Ink.GoodSoft, line = Ink.GoodSoft, pad = PaddingValues(16.dp), gap = 10.dp) {
        Txt(pluralStringResource(R.plurals.sites_now, now, now), 17f, color = Ink.GoodText, weight = 800)
        val (faces, more) = SitePageRules.faces(now)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (k in 0 until faces) Face(faceOf(siteId, k), 34.dp)
            if (more > 0) Tag(stringResource(R.string.site_page_plus, more), Ink.Surface, Ink.Text, Modifier.padding(start = 12.dp))
        }
        Txt(stringResource(R.string.site_page_now_note), 12.5f, color = Ink.GoodText)
    }
}

/**
 * "שלושה מספרים: 'ק״מ מסלולים', 'רכבלים', 'גובה במטרים'", a missing one as "לא ידוע". With "רגל ומייל לשעה" the
 * length is in miles and the altitudes in feet, and the two names say so (spec 10, rule 15; spec 11, "יחידות").
 */
@Composable
private fun Numbers(s: Site, units: app.skiin.core.units.UnitSystem) {
    val unknown = stringResource(R.string.site_page_unknown)
    val imperial = units == app.skiin.core.units.UnitSystem.Imperial
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(
                if (s.km > 0) SitePageRules.pisteLength(s.km, units) else unknown,
                stringResource(if (imperial) R.string.site_page_mi else R.string.site_page_km), Modifier.weight(1f), size = 21f,
            )
            Figure(if (s.lifts > 0) s.lifts.toString() else unknown, stringResource(R.string.site_page_lifts), Modifier.weight(1f), size = 21f)
            Figure(
                // inside a left-to-right isolate, or the RTL paragraph turns the range round (SiteText.altitudesShown)
                SitePageRules.altitudes(s.low, s.top, units)?.let { SiteText.ltr(it) } ?: unknown,
                stringResource(if (imperial) R.string.site_page_altitude_ft else R.string.site_page_altitude), Modifier.weight(1.7f), size = 21f,
            )
        }
    }
}

/**
 * One part of what skiers added. "חלק ריק: הטקסט '...' והכפתור 'היה הראשון להוסיף'. החלק לא מוסתר." With items: "הוסף"
 * in its title, up to 3 items, "הצג הכול (N)" and the link to add more.
 */
@Composable
private fun Part(
    kind: SiteSectionKind, items: List<SiteItem>, toName: String, modifier: Modifier = Modifier,
    onReport: (SiteItem) -> Unit = {}, onAdd: () -> Unit,
) {
    var expanded by rememberSaveable(kind) { mutableStateOf(false) }
    Card(modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), gap = 8.dp) {
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(kind.title), 17f, Modifier.weight(1f).semantics { heading() }, weight = 800)
            if (items.isNotEmpty()) {
                Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onAdd).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Txt(stringResource(R.string.site_page_add), 14.5f, color = Ink.Primary, weight = 700)
                }
            }
        }
        if (items.isEmpty()) {
            Txt(stringResource(R.string.site_page_empty, stringResource(kind.topic), toName), 13.5f, color = Ink.Dim, line = 20f)
            TextLink(stringResource(R.string.site_page_first), onAdd)
            return@Card
        }
        val n = SitePageRules.shownItems(items.size, expanded)
        items.take(n).forEachIndexed { k, it ->
            if (k > 0) RowLine()
            Item(it, onReport)
        }
        if (SitePageRules.showAll(items.size, expanded)) TextLink(stringResource(R.string.site_page_all, items.size), { expanded = true })
        TextLink(stringResource(R.string.site_page_missing), onAdd, color = Ink.Dim)
    }
}

/** "שם, מחיר, הערה, 'הוסיף/ה'": a missing price is left out. */
@Composable
private fun Item(it: SiteItem, onReport: (SiteItem) -> Unit) {
    // "הפריטים לא לחיצים"; a long press on an approved one opens "דווח על פריט שגוי" (spec 07, open question)
    val reportLabel = stringResource(R.string.w8_report_title)
    val press: Modifier = if (!SitePageRules.canReport(it)) Modifier else Modifier
        .pointerInput(it.id) { detectTapGestures(onLongPress = { _ -> onReport(it) }) }
        .semantics { onLongClick(reportLabel) { onReport(it); true } }
    Column(Modifier.fillMaxWidth().then(press).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(it.name, 15f, Modifier.weight(1f), weight = 700)
            it.price?.takeIf { p -> p.isNotBlank() }?.let { p -> Txt(p, 14f, color = Ink.Dim, maxLines = 1) }
        }
        if (it.note.isNotBlank()) Txt(it.note, 13.5f, line = 20f)
        // my own item still in review: "מוצג רק לי, בראש החלק שלו, עם התווית 'בבדיקה'"
        if (it.pending) Tag(stringResource(R.string.cm_pending), Ink.AmberSoft, Ink.Amber)
        else Txt(stringResource(if (it.female) R.string.site_page_by_f else R.string.site_page_by_m, it.by), 12f, color = Ink.Dim)
    }
}

/**
 * The four parts of what skiers added, with the states of spec 07: grey while the first answer comes; the copy kept
 * with "אין קליטה. מוצג המצב האחרון שידוע" and "עודכן לפני [זמן]"; without a copy, the message and "נסה שוב".
 */
@Composable
private fun CommunityParts(view: SitePageView, toName: String, act: SitePageActions) {
    if (view.loading) {
        for (k in SiteSectionKind.entries) Card(Modifier.fillMaxWidth().height(96.dp), bg = Ink.SurfaceHi) {}
        return
    }
    val problem = view.problem
    if (problem != null && view.copyAgeMs == null) {
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
            val offline = problem == app.skiin.community.LoadProblem.OFFLINE
            Txt(stringResource(if (offline) R.string.cm_offline_none else R.string.cm_error_none), 14.5f, weight = 700)
            TextLink(stringResource(R.string.cm_retry), act.retry)
        }
        return
    }
    if (problem != null) {
        val offline = problem == app.skiin.community.LoadProblem.OFFLINE
        Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft, line = Ink.AmberSoft, pad = PaddingValues(horizontal = 16.dp, vertical = 10.dp), gap = 2.dp) {
            Txt(stringResource(if (offline) R.string.cm_offline_copy else R.string.cm_error_copy), 14f, color = Ink.Amber, weight = 700)
            view.copyAgeMs?.let { Txt(stringResource(R.string.cm_updated, app.skiin.weather.ageText(it)), 12.5f, color = Ink.Amber) }
        }
    }
    val rent = remember { BringIntoViewRequester() }
    LaunchedEffect(view.part) {
        if (view.part != "rent") return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }          // after the first layout, when the part has its place
        rent.bringIntoView()
    }
    // the item a report is being written for; kept by its id, so a turn of the phone does not lose the question
    var reporting by rememberSaveable { mutableStateOf<String?>(null) }
    for (kind in SiteSectionKind.entries) {
        val m = if (kind == SiteSectionKind.Rent) Modifier.bringIntoViewRequester(rent) else Modifier
        Part(kind, view.community.of(kind), toName, m, onReport = { reporting = it.id }) { act.add(kind) }
    }
    SitePhotosPart(view.photos, toName, onAdd = act.addPhoto)
    val all = SiteSectionKind.entries.flatMap { view.community.of(it) }
    if (all.any { SitePageRules.canReport(it) }) Txt(stringResource(R.string.w8_report_hint), 12.5f, color = Ink.Dim)
    all.firstOrNull { it.id == reporting && SitePageRules.canReport(it) }?.let { item ->
        ReportDialog(item, send = { reason -> reporting = null; act.report(item.id, reason) }, close = { reporting = null })
    }
}

/** "דווח על פריט שגוי": the item's name, what is wrong with it (one of four), and the sending. */
@Composable
private fun ReportDialog(item: SiteItem, send: (ReportReason) -> Unit, close: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf(ReportReason.Wrong) }
    // a second tap on "שלח דיווח" before the dialog is gone sends nothing
    val done = remember { booleanArrayOf(false) }
    AskDialog(
        title = stringResource(R.string.w8_report_title), confirm = stringResource(R.string.w8_report_send),
        onConfirm = { if (!done[0]) { done[0] = true; send(reason) } }, dismiss = stringResource(R.string.cancel), onDismiss = close,
    ) {
        if (item.name.isNotBlank()) Txt(item.name, 15f, weight = 700)
        DialogText(stringResource(R.string.w8_report_what), dim = true)
        for (pair in ReportReason.entries.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (r in pair) ChoiceChip(stringResource(r.label), r == reason, onClick = { reason = r }, modifier = Modifier.weight(1f))
            }
        }
        DialogText(stringResource(R.string.w8_report_note), dim = true)
    }
}

/** The colour a piste grade is drawn in, as on the map. */
private fun colourOf(grade: Grade): Color = when (grade) {
    Grade.GREEN -> Ink.Good
    Grade.BLUE -> Ink.PisteBlue
    Grade.RED -> Ink.PisteRed
    else -> Ink.PisteBlack
}

private fun nameOf(grade: Grade): Int = when (grade) {
    Grade.GREEN -> R.string.grade_green
    Grade.BLUE -> R.string.grade_blue
    Grade.RED -> R.string.grade_red
    else -> R.string.grade_black
}

/**
 * "פס 'המסלולים לפי צבע' ומקרא": each colour's share of the pistes' length, and "החלוקה עוד לא אומתה" while the
 * server did not approve the split. Nothing at all without a split.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PisteBar(split: PisteSplit?) {
    val shares = SitePageRules.bar(split)
    if (shares.isEmpty()) return
    val words = shares.map { (g, pct) -> stringResource(R.string.w8_split_share, stringResource(nameOf(g)), pct) }
    val read = stringResource(R.string.w8_split_read, words.joinToString(", "))
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.w8_split_title), 17f, Modifier.weight(1f).semantics { heading() }, weight = 800)
            if (SitePageRules.unverified(split)) Tag(stringResource(R.string.w8_split_unverified), Ink.AmberSoft, Ink.Amber)
        }
        Row(
            Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).semantics { contentDescription = read },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for ((g, pct) in shares) Box(Modifier.weight(pct.toFloat()).height(14.dp).background(colourOf(g)))
        }
        // four colours do not fit one line on a narrow phone or with a large font: the legend goes on to a second line
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shares.forEachIndexed { k, (g, _) ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(colourOf(g), 10.dp)
                    Txt(words[k], 13.5f, maxLines = 1)
                }
            }
        }
    }
}
