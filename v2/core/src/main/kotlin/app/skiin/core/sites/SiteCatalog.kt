package app.skiin.core.sites

import app.skiin.core.Rules
import java.io.DataInputStream
import java.io.InputStream

/**
 * Every ski site the app knows, read from the asset `sites/sites.bin` (written by tools/build_site_catalog.py,
 * which describes the file). It answers the three questions of the recording: which sites are nearest, is a
 * place inside the recording range of a site, and is it inside the area of a site. Read-only and thread-safe.
 */
class SiteCatalog(val sites: List<Site>) {
    private val byId = sites.associateBy { it.id }

    fun site(id: String): Site? = if (id.isEmpty()) null else byId[id]

    /** The [n] sites whose centre is nearest, nearest first. */
    fun nearest(lat: Double, lon: Double, n: Int = Rules.GEOFENCE_MAX): List<Site> =
        sites.map { it to it.centreDistM(lat, lon) }.sortedBy { it.second }.take(n).map { it.first }

    /** The site whose recording range the place is in, the nearest centre first; null when "רחוק מאתרי סקי". */
    fun inRange(lat: Double, lon: Double): Site? {
        var best: Site? = null
        var bestD = Rules.RECORDING_RANGE_KM * 1000.0
        for (s in sites) {
            val d = s.centreDistM(lat, lon)
            if (d <= bestD) {
                bestD = d
                best = s
            }
        }
        return best
    }

    /**
     * The one answer to "which site is this place in" (spec 10, rule 5): the site whose area ("שטח האתר")
     * holds the place. Inside the areas of two sites it is the one whose outline is nearer, and inside both
     * outlines the one whose centre is nearer.
     */
    fun siteAt(lat: Double, lon: Double): Site? {
        val margin = Rules.SITE_MARGIN_KM * 1000.0
        var best: Site? = null
        var bestBorder = Double.MAX_VALUE
        var bestCentre = Double.MAX_VALUE
        for (s in sites) {
            val centre = s.centreDistM(lat, lon)
            if (centre > s.reachM + margin + FLAT_SLACK_M) continue
            val border = s.borderDistM(lat, lon)
            if (border > margin) continue
            if (border < bestBorder || (border == bestBorder && centre < bestCentre)) {
                best = s
                bestBorder = border
                bestCentre = centre
            }
        }
        return best
    }

    /** Could a position this vague ([accuracyM]) be inside the area of a site: is a sharper one worth asking for. */
    fun mayBeAtSite(lat: Double, lon: Double, accuracyM: Float): Boolean {
        val reach = Rules.SITE_MARGIN_KM * 1000.0 + accuracyM
        return sites.any { it.centreDistM(lat, lon) <= it.reachM + reach + FLAT_SLACK_M && it.borderDistM(lat, lon) <= reach }
    }

    companion object {
        /** The flat outline and the round earth differ by less than this over the width of a site, metres. */
        private const val FLAT_SLACK_M = 500.0

        /** Reads the asset. Throws on a damaged file. */
        fun read(input: InputStream): SiteCatalog = DataInputStream(input.buffered(1 shl 16)).use { d ->
            val magic = ByteArray(4)
            d.readFully(magic)
            require(String(magic, Charsets.US_ASCII) == "SKSC") { "not a site catalogue" }
            val version = d.readUnsignedByte()
            require(version in 1..2) { "unknown catalogue version" }
            val n = d.readInt()
            require(n in 0..100_000) { "bad site count" }
            val unit = d.readUnsignedShort().toDouble()
            val list = ArrayList<Site>(n)
            repeat(n) {
                val idBytes = ByteArray(6)
                d.readFully(idBytes)
                val id = idBytes.joinToString("") { "%02x".format(it) }
                val en = text(d)
                val he = text(d)
                val cc = List(d.readUnsignedByte()) {
                    val b = ByteArray(2)
                    d.readFully(b)
                    String(b, Charsets.US_ASCII)
                }
                val lat = d.readInt() / 1e5
                val lon = d.readInt() / 1e5
                val outline = List(d.readUnsignedByte()) {
                    val pn = d.readUnsignedByte()
                    DoubleArray(pn * 2) { d.readShort() * unit }
                }
                // version 2 adds the size of the site after the outline; version 1 files leave it at 0
                if (version >= 2) {
                    val km = d.readUnsignedShort() / 10.0
                    val lifts = d.readUnsignedShort()
                    val low = d.readShort().toInt()
                    val top = d.readShort().toInt()
                    list.add(Site(id, en, he, cc, lat, lon, outline, km, lifts, low, top))
                } else {
                    list.add(Site(id, en, he, cc, lat, lon, outline))
                }
            }
            SiteCatalog(list)
        }

        private fun text(d: DataInputStream): String {
            val b = ByteArray(d.readUnsignedShort())
            d.readFully(b)
            return String(b, Charsets.UTF_8)
        }
    }
}
