package app.skiin.core.packs

import kotlin.math.ceil

/** What a downloaded site needs when the index names another version than the phone has. */
enum class PackUpdate {
    /** The phone has the version of the index. */
    None,

    /**
     * Spec 10, rule 11: "עדכון מפה קטן לאתר, עד 1 MB, שנושא שינויים שהשרת פרסם": the server published a new map
     * version of the site. It downloads on any network, without a question and without the auto-update switch.
     */
    Small,

    /** A rebuilt pack: only on Wi-Fi, with "עדכון מפות אוטומטי" on and no guidance running, or by "עדכן". */
    Full,
}

/** One country as the screens show it, from the index and what the phone has. */
class CountryPlan(
    val cc: String,
    /** Sites in the country's pack. */
    val sites: Int,
    /** What a download of the country fetches now: every site not on the phone or not at the index's version. */
    val fetch: List<PackMap>,
    /** Sites of the country downloaded on the phone. */
    val onPhone: Int,
    /** What they take on the phone (the unpacked files). */
    val diskBytes: Long,
    /** "במכשיר": the user downloaded the country (or some of its sites are on the phone). */
    val downloaded: Boolean,
    /** Of [fetch], the sites that are on the phone at an older version, and what kind of update each is. */
    val updates: Map<String, PackUpdate>,
    /** The detail level of the country ([PackLevels.ofCountry]): what its row says and what its downloads fetch. */
    val level: PackLevel = PackLevel.Full,
    /**
     * What each site of [fetch] downloads: the whole site at [level], or the heights alone for a site that is on the
     * phone at "קלה" in a country that moved to "מלאה" ("יורדת רק התוספת").
     */
    val cost: Map<String, Long> = emptyMap(),
    /**
     * "עבור לרמה מלאה": what the move downloads, shown before it ("השורה מציגה את גודלה לפני ההורדה"). 0 for a
     * country that is at "מלאה" with nothing missing.
     */
    val upBytes: Long = 0L,
    /** False when the server has one size only for the country: no level to move to, no picker effect. */
    val hasLevels: Boolean = false,
) {
    /** The bytes a download of the country takes: the server's numbers of the sites it fetches. */
    val fetchBytes: Long = fetch.sumOf { cost[it.id] ?: it.bytes }

    /**
     * The bytes "הורד" takes when the download is asked for at [at]: a country with nothing on the phone comes at
     * the level chosen at that moment; one that is on the phone keeps its own.
     */
    fun fetchBytesAt(at: PackLevel): Long = if (downloaded) fetchBytes else fetch.sumOf { it.bytes(at) }

    /** "יש עדכון · [X] MB": a downloaded country with something new (a newer version, or a site added to it). */
    val hasUpdate: Boolean get() = downloaded && fetch.isNotEmpty()
}

/** The plain arithmetic of the downloads: sizes, space, which sites need what. Tested on the PC. */
object PackPlan {
    /** What site [map] needs, given the meta line the phone keeps for it (null: not downloaded, nothing to update). */
    fun update(map: PackMap, meta: PackMeta?): PackUpdate = when {
        meta == null -> PackUpdate.None
        meta.docEtag == map.version -> PackUpdate.None
        map.mapVersion != meta.mapVersion && map.bytes <= PackRules.SMALL_UPDATE_BYTES -> PackUpdate.Small
        else -> PackUpdate.Full
    }

    /**
     * Every country of [index] with what the phone has. [metas]: the meta line of each downloaded site; [disk]: the
     * bytes of each downloaded site's files; [chosen]: the countries the user downloaded. The app's own map
     * ([shipped]) is never fetched: it is on the phone with the app. [levels]: the detail level the user chose per
     * country; [fresh]: the level of new downloads (the picker).
     */
    fun countries(
        index: PackIndex, metas: Map<String, PackMeta?>, disk: Map<String, Long>, chosen: Set<String>, shipped: String,
        levels: Map<String, PackLevel> = emptyMap(), fresh: PackLevel = PackRules.DEFAULT_LEVEL,
    ): List<CountryPlan> = index.countries.map { c ->
        val here = c.maps.filter { it.id in metas && it.id != shipped }
        val level = PackLevels.ofCountry(levels[c.cc], here.map { metas[it.id] }, fresh)
        val cost = LinkedHashMap<String, Long>()
        var up = 0L
        for (m in c.maps) {
            if (m.id == shipped) continue
            val now = need(m, m.id in metas, metas[m.id], level)
            if (now != null) cost[m.id] = now
            up += need(m, m.id in metas, metas[m.id], PackLevel.Full) ?: 0L
        }
        val fetch = c.maps.filter { it.id in cost }
        CountryPlan(
            cc = c.cc,
            sites = c.maps.size,
            fetch = fetch,
            onPhone = here.size,
            diskBytes = here.sumOf { disk[it.id] ?: 0L },
            downloaded = c.cc in chosen || here.isNotEmpty(),
            // a site on the phone whose meta line cannot be read is of no known version: a whole fetch, not "None"
            updates = fetch.filter { it.id in metas }.associate { it.id to (metas[it.id]?.let { m -> update(it, m) } ?: PackUpdate.Full) },
            level = level,
            cost = cost,
            upBytes = up,
            hasLevels = c.maps.any { it.id != shipped && it.hasLight },
        )
    }

    /**
     * The bytes site [map] downloads to be on the phone at [level], null when it needs nothing. [onPhone] with
     * [meta]: its pack is there with that meta line (null: a line that cannot be read, a whole fetch). A site that
     * is there at "מלאה" in a country at "קלה" needs nothing: it only has more than asked.
     */
    fun need(map: PackMap, onPhone: Boolean, meta: PackMeta?, level: PackLevel): Long? {
        val want = map.served(level)
        return when {
            !onPhone || meta == null || meta.docEtag != map.version -> map.bytes(want)
            want == PackLevel.Full && meta.level == PackLevel.Light -> map.addOnBytes
            else -> null
        }
    }

    /** Whole MB as the spec shows them ("גודל ב-MB במספר שלם"), rounded up so that a small pack is never "0 MB". */
    fun mb(bytes: Long): Long = if (bytes <= 0L) 0L else ceil(bytes.toDouble() / PackRules.MB).toLong()

    /** GB with one decimal, for "פנויים במכשיר [X] GB". */
    fun gb(bytes: Long): Double = Math.floor(bytes.coerceAtLeast(0L).toDouble() / PackRules.GB * 10.0) / 10.0

    /**
     * "נדרש מקום פנוי של פי 1.5 מגודל ההורדה; כשאין, מוצג 'אין מספיק מקום במכשיר. חסרים [X] MB'": the MB missing
     * for a download of [bytes] with [free] bytes free on the phone, 0 when there is room.
     */
    fun shortMb(bytes: Long, free: Long): Long {
        val need = ceil(bytes * PackRules.SPACE_FACTOR).toLong()
        return if (need <= free) 0L else mb(need - free)
    }

    /**
     * The order of the first-run list (spec 11, "איפה אתה גולש בעיקר"): the country of the site the phone is at now
     * first ("מסומנת מראש ומוצגת ראשונה"), then by number of sites, the biggest first; ties by code.
     */
    fun firstRunOrder(countries: List<PackCountry>, hereCc: String?): List<PackCountry> =
        countries.sortedWith(compareBy<PackCountry>({ if (it.cc == hereCc) 0 else 1 }, { -it.maps.size }, { it.cc }))

    /**
     * "המדינה של האתר מסומנת מראש": the country to mark now in the first-run list, or null. The country of the phone
     * ([hereCc]) is often not known when the list first shows (the index or the first position comes a moment
     * later), so it is marked whenever it becomes known, once ([seeded]), and never after the user marked or
     * cleared a row ([touched]): the user's own choice is not changed under their finger.
     */
    fun preCheck(firstRun: Boolean, hereCc: String?, seeded: Boolean, touched: Boolean): String? =
        if (firstRun && !seeded && !touched) hereCc else null
}

/** What a press of "הורד" or "עדכן" leads to (spec 10, rule 11), before anything downloads. */
enum class PackGate {
    /** "אין קליטה. אפשר להוריד את המפה כשתחזור קליטה. ההקלטה ממשיכה": nothing is queued. */
    Offline,

    /** "אין מספיק מקום במכשיר. חסרים [X] MB": nothing is queued. */
    NoSpace,

    /** "ההורדה תשתמש ב-[N] MB מהחבילה הסלולרית. להוריד עכשיו?" with "הורד עכשיו" and "חכה ל-Wi-Fi". */
    Cellular,

    /** On Wi-Fi with room: it starts now. */
    Go,
}

/** The order of the checks of rule 11: reception first, then room, then the mobile-data question. */
fun PackPlan.gate(net: PackNet, bytes: Long, freeBytes: Long): PackGate = when {
    net == PackNet.None -> PackGate.Offline
    shortMb(bytes, freeBytes) > 0 -> PackGate.NoSpace
    net == PackNet.Cellular -> PackGate.Cellular
    else -> PackGate.Go
}

/**
 * "המפות תופסות [X] MB": the sum of the whole MB the rows under "במכשיר" show, so that the summary always equals the
 * rows and the settings row "מפות שהורדו" (spec 11, the checks of "מפות ואחסון").
 */
fun PackPlan.shownMb(plans: List<CountryPlan>): Long = plans.filter { it.onPhone > 0 }.sumOf { mb(it.diskBytes) }

/**
 * The order of the rows of "מפות ואחסון" (not in the spec): the countries of "איפה אתה גולש בעיקר" first, in the
 * order they were marked, then by number of sites, the biggest first; ties by code.
 */
fun PackPlan.order(plans: List<CountryPlan>, main: List<String>): List<CountryPlan> =
    plans.sortedWith(compareBy<CountryPlan>({ main.indexOf(it.cc).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { -it.sites }, { it.cc }))
