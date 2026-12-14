package app.skiin.universe

import android.content.res.AssetManager
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max

/**
 * Where every resort sits on the map of a universe (tools/build_universe.py -> tools/universe_blocks_asset.py):
 * a "block" is one resort or one linked ski domain, a rigid patch of the map. Positions are kilometres
 * east / north of the middle of the map picture, the same plane [GlobeMath.unitToMap] answers in.
 */
internal class UniverseBlocks(val blocks: List<Block>) {

    class Block(
        /** The id of the resort in the resort index (of the largest ski area of a linked domain). */
        val resortId: String,
        val name: String,
        val country: String,
        val xKm: Double,
        val yKm: Double,
        /** Radius of the patch around (x, y). */
        val rKm: Double,
        /** Kilometres of downhill runs. */
        val runsKm: Double,
    )

    /**
     * The resort at a map point: the one whose patch the point is in, else the nearest one no further
     * than [slackKm] from its edge (a finger is wide, and from far a resort is a dot).
     */
    fun at(xKm: Double, yKm: Double, slackKm: Double): Block? {
        var best: Block? = null
        var bestD = Double.MAX_VALUE
        for (b in blocks) {
            val d = max(0.0, hypot(b.xKm - xKm, b.yKm - yKm) - b.rKm)
            // (inside several patches: the bigger resort, it is the one that is seen)
            if (d < bestD || (d == bestD && best != null && b.runsKm > best.runsKm)) {
                bestD = d
                best = b
            }
        }
        return if (bestD <= slackKm) best else null
    }

    companion object {
        fun load(assets: AssetManager, base: String): UniverseBlocks {
            val o = JSONObject(assets.open("${base}_blocks.json").use { it.readBytes().toString(Charsets.UTF_8) })
            val a = o.getJSONArray("blocks")
            val out = ArrayList<Block>(a.length())
            for (i in 0 until a.length()) {
                val b = a.getJSONObject(i)
                out.add(
                    Block(
                        resortId = b.getString("id"),
                        name = b.optString("name"),
                        country = b.optString("cc"),
                        xKm = b.getDouble("x"),
                        yKm = b.getDouble("y"),
                        rKm = b.getDouble("r"),
                        runsKm = b.optDouble("km", 0.0),
                    ),
                )
            }
            return UniverseBlocks(out)
        }
    }
}
