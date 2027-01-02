package app.skiin.core.packs

/**
 * The meta line of a downloaded site (`packs/<site>.meta`, app.skiin.packs.PackStore): `<doc etag> <heights etag>
 * <map version> <bytes>`, and for a site at the detail level "קלה" a fifth word, `light`. The ETags are kept without
 * their quotes (`-` for a height grid that was thinned on the phone and is no file of the server); [bytes] are the
 * two `.gz` files as downloaded, the number the index gives for the site at its level. A line of four words is a
 * site at the level "מלאה": every pack downloaded before the levels existed is one.
 */
class PackMeta(
    val docEtag: String, val heightsEtag: String, val mapVersion: Int, val bytes: Long,
    val level: PackLevel = PackLevel.Full,
) {
    fun line(): String = "$docEtag ${heightsEtag.ifEmpty { NO_ETAG }} $mapVersion $bytes" + if (level == PackLevel.Light) " ${level.code}" else ""

    companion object {
        /** Null for a line that is not a meta line (an older or damaged file): the site then counts as stale. */
        fun parse(line: String?): PackMeta? {
            val p = line?.trim()?.split(' ')?.filter { it.isNotEmpty() } ?: return null
            if (p.size != 4 && p.size != 5) return null
            val v = p[2].toIntOrNull() ?: return null
            val b = p[3].toLongOrNull() ?: return null
            val level = if (p.size == 5) PackLevel.of(p[4]) ?: return null else PackLevel.Full
            return PackMeta(p[0], if (p[1] == NO_ETAG) "" else p[1], v, b, level)
        }

        /** Stands for an empty heights ETag, so that the line keeps its words. */
        const val NO_ETAG = "-"

        /** An ETag header as the server sends it (`"5febffc3f900"`, maybe weak) without the quotes; empty for none. */
        fun bare(etag: String?): String = etag?.trim()?.removePrefix("W/")?.trim('"') ?: ""
    }
}
