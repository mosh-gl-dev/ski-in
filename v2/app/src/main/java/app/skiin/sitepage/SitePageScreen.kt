package app.skiin.sitepage

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.sites.Site
import app.skiin.sites.SiteText
import app.skiin.ui.Card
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
    /** "גלשת כאן N ימים" (not in spec 07: the globe's card has it, and the page keeps it), 0 for none. */
    val days: Int,
    /** The latest holiday with a ski day here, for that row. */
    val trip: String?,
    /** "המפה במכשיר": "פתח את המפה" opens it. */
    val mapOnDevice: Boolean,
    /** "גולשי סקי-אין באתר עכשיו", 0 when it is not shown (0, too old, no reception). */
    val now: Int,
    val community: SiteCommunity,
)

/** What the page can ask for. */
class SitePageActions(
    val back: () -> Unit = {},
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
     * The download of the site's map, for when downloads exist (spec 07: "אם המפה לא הורדה, פותח את שאלת ההורדה").
     * Not offered on the screen yet: until then a site without its map says so.
     */
    val onDownload: (String) -> Unit = {},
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
        if (view.days > 0) Days(view.days, view.trip, act.openTrip)
        if (view.mapOnDevice) {
            Txt(stringResource(R.string.site_page_map_on_phone), 13f, color = Ink.Good)
            PrimaryButton(stringResource(R.string.site_page_open_map), act.openMap, height = 56.dp, textSize = 17f)
        } else {
            Txt(stringResource(R.string.site_page_map_not_ready), 14f, color = Ink.Dim)
        }
        OutlineButton(stringResource(R.string.site_page_plan), act.plan)
        TextLink(stringResource(R.string.site_page_globe), act.showOnGlobe)
        if (view.now > 0) NowCard(view.now, s.id)
        Numbers(s)
        // the bar of piste colours: the catalogue has no split yet, and "אם אין חלוקה כלל, הפס והמקרא לא מוצגים"
        val name = SiteText.title(s)
        val toName = stringResource(if (SitePageRules.hebrew(name)) R.string.site_page_to_he else R.string.site_page_to_latin, name)
        for (kind in SiteSectionKind.entries) Part(kind, view.community.of(kind), toName) { act.add(kind.addKind) }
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

/** "שלושה מספרים: 'ק״מ מסלולים', 'רכבלים', 'גובה במטרים'", a missing one as "לא ידוע". */
@Composable
private fun Numbers(s: Site) {
    val unknown = stringResource(R.string.site_page_unknown)
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(if (s.km > 0) SiteText.km(s.km) else unknown, stringResource(R.string.site_page_km), Modifier.weight(1f), size = 21f)
            Figure(if (s.lifts > 0) s.lifts.toString() else unknown, stringResource(R.string.site_page_lifts), Modifier.weight(1f), size = 21f)
            Figure(SiteText.altitudes(s.low, s.top) ?: unknown, stringResource(R.string.site_page_altitude), Modifier.weight(1.7f), size = 21f)
        }
    }
}

/**
 * One part of what skiers added. "חלק ריק: הטקסט '...' והכפתור 'היה הראשון להוסיף'. החלק לא מוסתר." With items: "הוסף"
 * in its title, up to 3 items, "הצג הכול (N)" and the link to add more.
 */
@Composable
private fun Part(kind: SiteSectionKind, items: List<SiteItem>, toName: String, onAdd: () -> Unit) {
    var expanded by rememberSaveable(kind) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), gap = 8.dp) {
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
            Item(it)
        }
        if (SitePageRules.showAll(items.size, expanded)) TextLink(stringResource(R.string.site_page_all, items.size), { expanded = true })
        TextLink(stringResource(R.string.site_page_missing), onAdd, color = Ink.Dim)
    }
}

/** "שם, מחיר, הערה, 'הוסיף/ה'": a missing price is left out. */
@Composable
private fun Item(it: SiteItem) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(it.name, 15f, Modifier.weight(1f), weight = 700)
            it.price?.takeIf { p -> p.isNotBlank() }?.let { p -> Txt(p, 14f, color = Ink.Dim, maxLines = 1) }
        }
        if (it.note.isNotBlank()) Txt(it.note, 13.5f, line = 20f)
        Txt(stringResource(if (it.female) R.string.site_page_by_f else R.string.site_page_by_m, it.by), 12f, color = Ink.Dim)
    }
}
