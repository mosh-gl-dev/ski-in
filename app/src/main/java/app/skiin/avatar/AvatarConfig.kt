package app.skiin.avatar

import android.content.Context
import app.skiin.data.DeviceIdentity
import org.json.JSONObject

/**
 * Look of one device's 3D character. Small, immutable, serialised as a compact JSON string that is
 * stored in Prefs (via [DeviceIdentity.setAvatarJson]) and travels with the device identity
 * (export 'D' record, sync payload, GET /latest).
 *
 * Colours are opaque ARGB ints (0xFFRRGGBB).
 *
 * Baseline implementation by SCAFFOLD; the AVATAR role owns this file and may extend it
 * (keep the JSON keys backward compatible: m, j, p, h, g, s, b).
 */
data class AvatarConfig(
    val mode: Mode = Mode.SKI,
    val jacket: Int = 0xFFE53935.toInt(),
    val pants: Int = 0xFF263238.toInt(),
    val helmet: Int = 0xFFFDD835.toInt(),
    val goggles: Int = 0xFF29B6F6.toInt(),
    /** Skis or snowboard. */
    val gear: Int = 0xFF7E57C2.toInt(),
    val boots: Int = 0xFF37474F.toInt(),
) {
    enum class Mode { SKI, SNOWBOARD }

    /** The customisable parts, in the order the editor shows them. */
    enum class Part { JACKET, PANTS, HELMET, GOGGLES, GEAR, BOOTS }

    /** Colour (opaque ARGB) of one part. */
    fun colorOf(part: Part): Int = when (part) {
        Part.JACKET -> jacket
        Part.PANTS -> pants
        Part.HELMET -> helmet
        Part.GOGGLES -> goggles
        Part.GEAR -> gear
        Part.BOOTS -> boots
    }

    /** Copy with one part recoloured (alpha is forced opaque). */
    fun with(part: Part, color: Int): AvatarConfig {
        val c = color or 0xFF000000.toInt()
        return when (part) {
            Part.JACKET -> copy(jacket = c)
            Part.PANTS -> copy(pants = c)
            Part.HELMET -> copy(helmet = c)
            Part.GOGGLES -> copy(goggles = c)
            Part.GEAR -> copy(gear = c)
            Part.BOOTS -> copy(boots = c)
        }
    }

    /** Compact JSON, e.g. {"m":"ski","j":"#E53935",...}. */
    fun toJson(): String = JSONObject()
        .put("m", if (mode == Mode.SNOWBOARD) "board" else "ski")
        .put("j", hex(jacket))
        .put("p", hex(pants))
        .put("h", hex(helmet))
        .put("g", hex(goggles))
        .put("s", hex(gear))
        .put("b", hex(boots))
        .toString()

    companion object {
        @JvmField
        val DEFAULT = AvatarConfig()

        /** ~12 nice colours offered for every part in the editor. */
        @JvmField
        val PALETTE: IntArray = intArrayOf(
            0xFFE53935.toInt(), // red
            0xFFFB8C00.toInt(), // orange
            0xFFFDD835.toInt(), // yellow
            0xFF7CB342.toInt(), // green
            0xFF00897B.toInt(), // teal
            0xFF29B6F6.toInt(), // sky
            0xFF1E66F5.toInt(), // blue
            0xFF7E57C2.toInt(), // purple
            0xFFEC407A.toInt(), // pink
            0xFFF5F5F5.toInt(), // white
            0xFF90A4AE.toInt(), // grey
            0xFF263238.toInt(), // near black
        )

        /** Parses [json]; returns [DEFAULT] (or [fallback]) for null / blank / malformed input. Never throws. */
        @JvmStatic
        @JvmOverloads
        fun fromJson(json: String?, fallback: AvatarConfig = DEFAULT): AvatarConfig {
            if (json.isNullOrBlank()) return fallback
            return try {
                val o = JSONObject(json)
                AvatarConfig(
                    mode = if (o.optString("m") == "board") Mode.SNOWBOARD else Mode.SKI,
                    jacket = color(o.optString("j"), fallback.jacket),
                    pants = color(o.optString("p"), fallback.pants),
                    helmet = color(o.optString("h"), fallback.helmet),
                    goggles = color(o.optString("g"), fallback.goggles),
                    gear = color(o.optString("s"), fallback.gear),
                    boots = color(o.optString("b"), fallback.boots),
                )
            } catch (_: Throwable) {
                fallback
            }
        }

        /**
         * Config to render for any device: its own JSON when known, otherwise a deterministic,
         * distinct-looking variation derived from the deviceId (so unknown devices do not all look alike).
         */
        @JvmStatic
        fun forDevice(deviceId: String, json: String?): AvatarConfig {
            val h = deviceId.hashCode()
            val n = PALETTE.size
            val variant = AvatarConfig(
                mode = if ((h ushr 3) and 1 == 0) Mode.SKI else Mode.SNOWBOARD,
                jacket = PALETTE[Math.floorMod(h, 9)],
                pants = PALETTE[9 + Math.floorMod(h / 7, n - 9)],
                helmet = PALETTE[Math.floorMod(h / 13, n)],
                goggles = PALETTE[Math.floorMod(h / 31, 9)],
                gear = PALETTE[Math.floorMod(h / 53, 9)],
                boots = DEFAULT.boots,
            )
            return fromJson(json, variant)
        }

        /** This device's avatar from Prefs. */
        @JvmStatic
        fun load(context: Context): AvatarConfig = try {
            // Same rule as every other phone applies to this device: saved JSON if any, else the
            // deterministic variation of the deviceId - so an avatar that was never edited looks
            // identical on all phones.
            forDevice(DeviceIdentity.deviceId(context), DeviceIdentity.avatarJson(context))
        } catch (_: Throwable) {
            DEFAULT
        }

        /** A random but pleasant combination from [PALETTE] (jacket and pants never share a colour). */
        @JvmStatic
        fun random(mode: Mode, rnd: java.util.Random = java.util.Random()): AvatarConfig {
            val n = PALETTE.size
            val jacket = rnd.nextInt(n)
            var pants = rnd.nextInt(n)
            if (pants == jacket) pants = (pants + 1 + rnd.nextInt(n - 1)) % n
            return AvatarConfig(
                mode = mode,
                jacket = PALETTE[jacket],
                pants = PALETTE[pants],
                helmet = PALETTE[rnd.nextInt(n)],
                goggles = PALETTE[rnd.nextInt(n)],
                gear = PALETTE[rnd.nextInt(n)],
                boots = PALETTE[rnd.nextInt(n)],
            )
        }

        /** Persists this device's avatar (Prefs + devices table + identity timestamp). */
        @JvmStatic
        fun save(context: Context, config: AvatarConfig) {
            DeviceIdentity.setAvatarJson(context, config.toJson())
        }

        private fun hex(c: Int): String = String.format("#%06X", c and 0xFFFFFF)

        private fun color(s: String?, def: Int): Int {
            if (s.isNullOrEmpty()) return def
            return try {
                val t = s.trim().removePrefix("#")
                if (t.length != 6) def else (0xFF000000.toInt() or t.toInt(16))
            } catch (_: Throwable) {
                def
            }
        }
    }
}
