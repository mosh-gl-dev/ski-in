package app.skiin.planet

import app.skiin.resorts.Resort

/** Something on the planet that has a name and can be flown to: a site, a ski area inside it, a village. */
internal class PlanetFind(val site: PlanetSite, val part: PlanetPart?, val place: PlanetPlace?) {
    val title: String get() = part?.title ?: place?.let { it.nameHe.ifEmpty { it.name } } ?: site.title
    val latin: String get() = part?.name ?: place?.name ?: site.name
    val at: FloatArray get() = part?.p ?: place?.p ?: site.heart
}

/**
 * The search of the planet. A big site is one entry of the map but many names in the head of a skier
 * (Cortina and Val Gardena are the same site): each of its ski areas and villages is found by itself.
 */
internal class PlanetFinder(p: Planet) {

    private class Row(val find: PlanetFind, val key: String, val rank: Int)

    private val rows = ArrayList<Row>()

    init {
        for (s in p.sites.sortedByDescending { it.km }) {
            // "Dolomiti (Sella Ronda – Val Gardena – Cortina)": the name is Dolomiti; who types Cortina wants Cortina, when it is there by itself
            val names = listOf(s.name, s.nameHe, s.destName, s.destNameHe)
            rows.add(Row(PlanetFind(s, null, null), Resort.fold(names.joinToString(" ") { it.substringBefore('(') }), 0))
            val inBrackets = names.joinToString(" ") { it.substringAfter('(', "") }
            if (inBrackets.isNotBlank()) rows.add(Row(PlanetFind(s, null, null), Resort.fold(inBrackets), 3))
            for (q in s.parts) rows.add(Row(PlanetFind(s, q, null), Resort.fold((listOf(q.name, q.nameHe) + q.also).joinToString(" ")), 1))
            for (q in s.places) if (q.kind == 2) rows.add(Row(PlanetFind(s, null, q), Resort.fold(q.name + " " + q.nameHe), 2))
        }
    }

    /** Every word of [query] must be in one of the names. Nothing typed: the sites, the biggest first. */
    fun find(query: String): List<PlanetFind> {
        val words = words(query)
        if (words.isEmpty()) return rows.filter { it.rank == 0 }.map { it.find }
        val hits = rows.filter { r -> words.all { r.key.contains(it) } }.ifEmpty { wholeSites(words) }
        // who begins a word with what was typed comes before who only has it somewhere in the middle
        val best = hits.sortedWith(compareBy<Row> { r -> if (words.all { (" " + r.key).contains(" $it") }) 0 else 1 }.thenBy { it.rank })
        // a village and the ski area of the same name are one answer
        val seen = HashSet<String>()
        return best.map { it.find }.filter { seen.add(it.site.id + "|" + it.title) }
    }

    /** The sites whose whole name, brackets and all, has every word: "dolomiti cortina". */
    private fun wholeSites(words: List<String>): List<Row> = rows.groupBy { it.find.site }
        .filter { (_, r) -> words.all { w -> r.any { it.find.part == null && it.find.place == null && it.key.contains(w) } } }
        .map { (_, r) -> r.first { it.rank == 0 } }

    /** What somebody meant who looked for [query] elsewhere and was sent to [site]: the ski area or village of it, or null for all of it. */
    fun inside(site: PlanetSite, query: String): PlanetFind? {
        val words = words(query)
        if (words.isEmpty()) return null
        val mine = rows.filter { it.find.site === site && words.all { w -> (" " + it.key).contains(" $w") } }
        if (mine.any { it.rank == 0 }) return null
        return mine.filter { it.rank < 3 }.minByOrNull { it.rank }?.find
    }

    private fun words(q: String) = Resort.fold(q).split(' ', ',', '/', '-', '–').filter { it.isNotEmpty() }
}
