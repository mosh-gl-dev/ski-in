package app.skiin.core.rec

import app.skiin.core.Rules
import java.util.Locale

/** One raw position exactly as the phone reported it. Nothing is dropped or corrected at recording time. */
data class Fix(
    val timeMs: Long,
    val elapsedNs: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val hAcc: Float?,
    val vAcc: Float?,
    val speed: Float?,
    val speedAcc: Float?,
    val bearing: Float?,
    val provider: String,
    val pressureHpa: Float?,
    val battery: Int?,
    val mock: Boolean,
) {
    /** Spec term "usable position": accurate enough and measured by satellites. */
    val usable: Boolean
        get() = provider == "gps" && hAcc != null && hAcc <= Rules.USABLE_ACCURACY_M
}

/**
 * The recording line format. P and E lines are the same as in the first app (CsvFormat v1), so the
 * existing PC tools read both. B is new: pressure only, written when there may be no position at all.
 *
 * ```
 * H,<formatVersion>,<deviceId>,<nickname>,<timeMs>,<appVersion>
 * P,<deviceId>,<timeMs>,<elapsedNs>,<lat>,<lon>,<alt>,<mslAlt>,<hAcc>,<vAcc>,<speed>,<speedAcc>,<bearing>,<provider>,<pressureHpa>,<battery>,<isMock>
 * B,<deviceId>,<timeMs>,<elapsedNs>,<pressureHpa>
 * E,<deviceId>,<timeMs>,<type>,<detail>
 * ```
 */
object RecFormat {
    const val VERSION = 1

    fun header(deviceId: String, timeMs: Long, appVersion: String): String =
        "H,$VERSION,${text(deviceId)},,$timeMs,${text(appVersion)}"

    fun point(deviceId: String, f: Fix): String = buildString(160) {
        append("P,").append(text(deviceId)).append(',')
        append(f.timeMs).append(',').append(f.elapsedNs).append(',')
        append(String.format(Locale.US, "%.7f", f.lat)).append(',')
        append(String.format(Locale.US, "%.7f", f.lon)).append(',')
        append(num(f.alt)).append(',').append(',') // mslAlt is not recorded
        append(num(f.hAcc)).append(',').append(num(f.vAcc)).append(',')
        append(num(f.speed)).append(',').append(num(f.speedAcc)).append(',')
        append(num(f.bearing)).append(',').append(text(f.provider)).append(',')
        append(num(f.pressureHpa)).append(',').append(f.battery?.toString() ?: "").append(',')
        append(if (f.mock) '1' else '0')
    }

    fun baro(deviceId: String, timeMs: Long, elapsedNs: Long, pressureHpa: Float): String =
        "B,${text(deviceId)},$timeMs,$elapsedNs,${num(pressureHpa)}"

    fun event(deviceId: String, timeMs: Long, type: String, detail: String): String =
        "E,${text(deviceId)},$timeMs,${text(type)},${text(detail)}"

    /** Up to 3 decimals, trailing zeros trimmed, empty for null. */
    fun num(v: Number?): String {
        if (v == null) return ""
        val d = v.toDouble()
        if (d.isNaN() || d.isInfinite()) return ""
        var s = String.format(Locale.US, "%.3f", d)
        if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
        return if (s == "-0") "0" else s
    }

    /** RFC-4180 quoting; a record never spans lines. */
    fun text(s: String): String {
        val clean = s.replace('\r', ' ').replace('\n', ' ')
        return if (clean.contains(',') || clean.contains('"')) "\"" + clean.replace("\"", "\"\"") + "\"" else clean
    }
}
