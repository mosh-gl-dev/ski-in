package app.skiin.universe

import android.content.res.AssetManager
import org.json.JSONObject

/**
 * The flat picture of a universe and how it lies on its globe (assets/universe/<name>.webp + .json,
 * made on the PC from the preview of the bake). The centre of the picture is the centre of the map.
 */
internal class UniverseMap(
    /** Asset path of the picture. */
    val asset: String,
    val widthPx: Int,
    val heightPx: Int,
    val kmPerPx: Double,
    /** Radius of the fictional planet. */
    val radiusKm: Double,
    /** Colour of the sea in the picture, 0..1; the rest of the globe is painted with it. */
    val sea: FloatArray,
) {
    val widthKm: Double get() = widthPx * kmPerPx
    val heightKm: Double get() = heightPx * kmPerPx

    companion object {
        const val EUROPE = "universe/eu_preview"

        fun load(assets: AssetManager, base: String): UniverseMap {
            val o = JSONObject(assets.open("$base.json").use { it.readBytes().toString(Charsets.UTF_8) })
            val size = o.getJSONArray("size_px")
            val rgb = o.getJSONArray("sea_rgb")
            return UniverseMap(
                asset = "$base.webp",
                widthPx = size.getInt(0),
                heightPx = size.getInt(1),
                kmPerPx = o.getDouble("km_per_px"),
                radiusKm = o.getDouble("globe_radius_km"),
                sea = floatArrayOf(rgb.getInt(0) / 255f, rgb.getInt(1) / 255f, rgb.getInt(2) / 255f),
            )
        }
    }
}
