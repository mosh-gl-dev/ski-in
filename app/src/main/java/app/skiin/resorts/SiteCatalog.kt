package app.skiin.resorts

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The ski world the way a skier thinks of it (asset `resort_sites.json.gz`, written by
 * tools/build_resort_groups.py):
 *
 *  - a [SkiSite] is one ski domain: every lift and piste that are linked, whatever the map calls
 *    the parts (Les Trois Vallées is one site; Courchevel, Méribel and Val Thorens are its other names);
 *  - a [SkiDest] is a destination: a site and the smaller ones that go with it (Ischgl with Galtür,
 *    Kappl and See);
 *  - a [SkiGroup] is a geographic group of sites (Austria; the Caucasus with Turkey; ...), each one
 *    a universe of its own. A resort across a border is in both groups.
 *
 * Pure data, immutable after [read].
 */
class SkiGroup(val id: String, val he: String, val en: String)

class SkiSite(
    val id: String,
    val title: String,
    /** Hebrew name, "" when there is none. */
    val he: String,
    /** Other names: the areas merged into the site, other spellings. */
    val alias: List<String>,
    /** Ticket alliances the site is part of (Dolomiti Superski, Ski amadé). */
    val passes: List<String>,
    val villages: List<String>,
    val groups: List<String>,
    val countries: List<String>,
    val km: Float,
    val lifts: Int,
    val minEl: Int,
    val maxEl: Int,
    val lat: Double,
    val lon: Double,
    /** Ids of the world index ([ResortIndex]) areas of this site, the one that covers most first. */
    val areas: List<String>,
    val destId: String,
) {
    val displayName: String get() = if (he.isNotEmpty()) he else title
}

class SkiDest(val id: String, val title: String, val he: String, val members: List<SkiSite>, val groups: List<String>) {
    val anchor: SkiSite get() = members[0]
    val km: Float = members.fold(0f) { s, m -> s + m.km }
    val lifts: Int = members.sumOf { it.lifts }
    val displayName: String get() = if (he.isNotEmpty()) he else title
}

/** One line of the list: a destination, or a site that stands alone (or is shown inside its destination). */
class SiteRow(val dest: SkiDest?, val site: SkiSite, val child: Boolean = false) {
    val title: String get() = dest?.title ?: site.title
    val he: String get() = dest?.he ?: site.he
    val km: Float get() = dest?.km ?: site.km
    val lifts: Int get() = dest?.lifts ?: site.lifts
    val groups: List<String> get() = dest?.groups ?: site.groups

    /** The names under the title: for a destination its sites, then the other names and villages. */
    val subNames: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val out = LinkedHashSet<String>()
        if (he.isNotEmpty()) out.add(title)
        if (dest != null) {
            for (m in dest.members) out.add(m.title)
            for (m in dest.members) out.addAll(m.alias)
        } else {
            out.addAll(site.alias)
            out.addAll(site.villages)
            out.addAll(site.passes)
        }
        out.remove("")
        out.toList()
    }

    val searchKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val sb = StringBuilder()
        sb.append(title).append(' ').append(he)
        for (m in dest?.members ?: listOf(site)) {
            sb.append(' ').append(m.title).append(' ').append(m.he)
            for (a in m.alias) sb.append(' ').append(a)
            for (a in m.villages) sb.append(' ').append(a)
            for (a in m.passes) sb.append(' ').append(a)
        }
        Resort.fold(sb.toString())
    }

    /**
     * What of this row somebody meant who typed [query]: its own name, or one of the many it holds
     * (Cortina in the Dolomites, Courchevel in Les Trois Vallées): the site that has that name, and the name.
     */
    fun meant(query: String): Pair<SkiSite, String> {
        val own = if (he.isNotEmpty()) he else title
        val words = Resort.fold(query).split(' ', ',', '/', '-').filter { it.isNotEmpty() }
        fun has(s: String) = (" " + Resort.fold(s).replace('-', ' ')).let { k -> words.all { k.contains(" $it") } }
        // (what stands in brackets is a list of places, not the name: who types one of them wants that one)
        if (words.isEmpty() || has(he.substringBefore('(')) || has(title.substringBefore('('))) return site to own
        val members = dest?.members ?: listOf(site)
        for (m in members) if (has(m.he) || has(m.title)) return m to m.displayName
        // (the shortest of them: "Cortina", not "Cortina - Faloria - Cristallo")
        for (m in members) (m.alias + m.villages).filter { has(it) }.minByOrNull { it.length }?.let { return m to it }
        return site to own
    }

    fun distanceM(lat: Double, lon: Double): Double {
        var best = Double.MAX_VALUE
        for (m in dest?.members ?: listOf(site)) {
            val dx = (lon - m.lon) * Resort.M_PER_DEG * cos(Math.toRadians((lat + m.lat) / 2.0))
            val dy = (lat - m.lat) * Resort.M_PER_DEG
            val d = sqrt(dx * dx + dy * dy)
            if (d < best) best = d
        }
        return best
    }
}

class SiteCatalog(val groups: List<SkiGroup>, val sites: List<SkiSite>, val dests: List<SkiDest>) {

    private val destById = dests.associateBy { it.id }

    /** Destinations and the sites outside any destination, biggest first. */
    val rows: List<SiteRow> = (dests.map { SiteRow(it, it.anchor) } + sites.filter { it.destId.isEmpty() || destById[it.destId] == null }.map { SiteRow(null, it) })
        .sortedWith(compareByDescending<SiteRow> { it.km }.thenBy { it.title })

    fun group(id: String): SkiGroup? = groups.firstOrNull { it.id == id }

    /** How many list rows a group has (for nothing but showing it). */
    fun count(groupId: String): Int = rows.count { groupId in it.groups }

    /**
     * Rows matching [query] (every word must occur in a name, another name, a village or a ski
     * pass of the row, accents ignored, Hebrew too) inside [groupId] ("" = the world). With a known
     * position nearest first, else biggest first. Without a query the village tows stay out.
     */
    fun search(query: String, groupId: String = "", lat: Double = Double.NaN, lon: Double = Double.NaN, limit: Int = 300): List<SiteRow> {
        val words = Resort.fold(query).split(' ', ',', '/', '-').filter { it.isNotEmpty() }
        val out = ArrayList<SiteRow>()
        for (r in rows) {
            if (groupId.isNotEmpty() && groupId !in r.groups) continue
            if (words.isEmpty() && r.km < 1f && r.lifts < 2) continue
            var ok = true
            for (w in words) if (!r.searchKey.contains(w)) { ok = false; break }
            if (ok) out.add(r)
        }
        if (!lat.isNaN() && !lon.isNaN()) out.sortBy { it.distanceM(lat, lon) }
        return if (out.size > limit) out.subList(0, limit) else out
    }

    companion object {
        /** Reads the gzip JSON asset. Throws on a damaged file. */
        fun read(gz: InputStream): SiteCatalog {
            // (the build unpacks .gz assets and drops the ending: the file may arrive either way)
            val buf = java.io.BufferedInputStream(gz, 1 shl 16)
            buf.mark(4)
            val zipped = buf.read() == 0x1f && buf.read() == 0x8b
            buf.reset()
            val text = (if (zipped) GZIPInputStream(buf, 1 shl 16) else buf).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            val groups = ArrayList<SkiGroup>()
            val ga = root.getJSONArray("groups")
            for (i in 0 until ga.length()) {
                val g = ga.getJSONObject(i)
                groups.add(SkiGroup(g.getString("id"), g.optString("he"), g.optString("en")))
            }
            val sites = ArrayList<SkiSite>()
            val byId = HashMap<String, SkiSite>()
            val sa = root.getJSONArray("sites")
            for (i in 0 until sa.length()) {
                val s = sa.getJSONObject(i)
                val site = SkiSite(
                    id = s.getString("i"), title = s.optString("t"), he = s.optString("h"),
                    alias = strings(s.optJSONArray("a")), passes = strings(s.optJSONArray("p")), villages = strings(s.optJSONArray("l")),
                    groups = strings(s.optJSONArray("g")), countries = strings(s.optJSONArray("c")),
                    km = s.optDouble("k", 0.0).toFloat(), lifts = s.optInt("n", 0),
                    minEl = s.optInt("lo", Resort.NO_ELE), maxEl = s.optInt("hi", Resort.NO_ELE),
                    lat = s.optDouble("la", 0.0), lon = s.optDouble("ln", 0.0),
                    areas = strings(s.optJSONArray("r")), destId = s.optString("d"),
                )
                sites.add(site)
                byId[site.id] = site
            }
            val dests = ArrayList<SkiDest>()
            val da = root.optJSONArray("dests") ?: JSONArray()
            for (i in 0 until da.length()) {
                val d = da.getJSONObject(i)
                val mem = strings(d.optJSONArray("m")).mapNotNull { byId[it] }
                if (mem.size < 2) continue
                dests.add(SkiDest(d.getString("i"), d.optString("t"), d.optString("h"), mem, strings(d.optJSONArray("g"))))
            }
            return SiteCatalog(groups, sites, dests)
        }

        private fun strings(a: JSONArray?): List<String> {
            if (a == null || a.length() == 0) return emptyList()
            val out = ArrayList<String>(a.length())
            for (i in 0 until a.length()) out.add(a.optString(i))
            return out
        }
    }
}
