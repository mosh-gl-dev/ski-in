package app.skiin.core.packs

/**
 * The meta line of a downloaded site (`packs/<site>.meta`, app.skiin.packs.PackStore): `<doc etag> <heights etag>
 * <map version> <bytes>`. The ETags are kept without their quotes; [bytes] are the two `.gz` files as downloaded,
 * the number the index gives for the site.
 */
class PackMeta(val docEtag: String, val heightsEtag: String, val mapVersion: Int, val bytes: Long) {
    fun line(): String = "$docEtag $heightsEtag $mapVersion $bytes"

    companion object {
        /** Null for a line that is not a meta line (an older or damaged file): the site then counts as stale. */
        fun parse(line: String?): PackMeta? {
            val p = line?.trim()?.split(' ')?.filter { it.isNotEmpty() } ?: return null
            if (p.size != 4) return null
            val v = p[2].toIntOrNull() ?: return null
            val b = p[3].toLongOrNull() ?: return null
            return PackMeta(p[0], p[1], v, b)
        }

        /** An ETag header as the server sends it (`"5febffc3f900"`, maybe weak) without the quotes; empty for none. */
        fun bare(etag: String?): String = etag?.trim()?.removePrefix("W/")?.trim('"') ?: ""
    }
}
