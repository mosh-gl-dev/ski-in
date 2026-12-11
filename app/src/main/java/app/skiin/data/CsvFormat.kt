package app.skiin.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The ONE line format shared by export (io.CsvExporter), import (io.CsvImporter) and server sync
 * (sync.SyncEngine upload bodies / GET /points responses). UTF-8, one record per line, '\n' line ends.
 *
 * First column = record type:
 * ```
 * H,<formatVersion>,<deviceId>,<nickname>,<exportTimeMs>,<appVersion>
 * D,<deviceId>,<nickname>,<avatarJson>,<updatedMs>
 * P,<deviceId>,<timeMs>,<elapsedRealtimeNs>,<lat>,<lon>,<alt>,<mslAlt>,<hAcc>,<vAcc>,<speed>,<speedAcc>,<bearing>,<provider>,<pressureHpa>,<battery>,<isMock 0|1>
 * E,<deviceId>,<timeMs>,<type>,<detail>
 * M,<editId>,<deviceId>,<timeMs>,<kind>,<lat>,<lon>,<radiusM>,<heightDeltaM>,<geometry>,<note>,<deleted 0|1>
 * ```
 * - null numeric values are empty fields.
 * - text fields are RFC-4180 quoted when they contain `,` `"` (quotes doubled); CR/LF inside text
 *   are replaced by a space so a record never spans lines.
 * - lines starting with `#` and blank lines are ignored; unknown record types are skipped (forward compatible).
 * - lat/lon are written with 7 decimals, everything else with up to 3 decimals (trailing zeros trimmed).
 * - decoding is tolerant: missing trailing fields are treated as null/empty.
 *
 * Encoders append to a caller-owned StringBuilder and do NOT append the line terminator.
 * This object is stateless and thread-safe.
 */
object CsvFormat {

    const val VERSION = 1
    const val FILE_EXTENSION = ".csv.gz"
    const val MIME_TYPE = "application/gzip"

    // ------------------------------------------------------------------ records

    sealed class Record {
        data class Header(
            val version: Int,
            val deviceId: String,
            val nickname: String,
            val exportTimeMs: Long,
            val appVersion: String,
        ) : Record()

        data class Device(val device: DeviceEntity) : Record()
        data class Point(val point: PointEntity) : Record()
        data class Event(val event: EventEntity) : Record()
        data class MapEdit(val edit: MapEditEntity) : Record()

        /** Blank line or `#` comment. */
        object Blank : Record()

        /** Well-formed line of a record type this version does not know; skip silently. */
        data class Unknown(val type: String) : Record()
    }

    // ------------------------------------------------------------------ encode

    @JvmStatic
    fun encodeHeader(sb: StringBuilder, deviceId: String, nickname: String, exportTimeMs: Long, appVersion: String) {
        sb.append("H,").append(VERSION).append(',')
        text(sb, deviceId); sb.append(',')
        text(sb, nickname); sb.append(',')
        sb.append(exportTimeMs).append(',')
        text(sb, appVersion)
    }

    @JvmStatic
    fun encodeDevice(sb: StringBuilder, d: DeviceEntity) {
        sb.append("D,")
        text(sb, d.deviceId); sb.append(',')
        text(sb, d.nickname); sb.append(',')
        text(sb, d.avatarJson); sb.append(',')
        sb.append(d.updatedMs)
    }

    @JvmStatic
    fun encodePoint(sb: StringBuilder, p: PointEntity) {
        sb.append("P,")
        text(sb, p.deviceId); sb.append(',')
        sb.append(p.timeMs).append(',')
        sb.append(p.elapsedRealtimeNs).append(',')
        fixed(sb, p.lat, 7); sb.append(',')
        fixed(sb, p.lon, 7); sb.append(',')
        num(sb, p.alt); sb.append(',')
        num(sb, p.mslAlt); sb.append(',')
        num(sb, p.hAcc); sb.append(',')
        num(sb, p.vAcc); sb.append(',')
        num(sb, p.speed); sb.append(',')
        num(sb, p.speedAcc); sb.append(',')
        num(sb, p.bearing); sb.append(',')
        text(sb, p.provider); sb.append(',')
        num(sb, p.pressureHpa); sb.append(',')
        if (p.battery != null) sb.append(p.battery)
        sb.append(',')
        sb.append(if (p.isMock) '1' else '0')
    }

    @JvmStatic
    fun encodeEvent(sb: StringBuilder, e: EventEntity) {
        sb.append("E,")
        text(sb, e.deviceId); sb.append(',')
        sb.append(e.timeMs).append(',')
        text(sb, e.type); sb.append(',')
        text(sb, e.detail)
    }

    @JvmStatic
    fun encodeMapEdit(sb: StringBuilder, m: MapEditEntity) {
        sb.append("M,")
        text(sb, m.editId); sb.append(',')
        text(sb, m.deviceId); sb.append(',')
        sb.append(m.timeMs).append(',')
        text(sb, m.kind); sb.append(',')
        fixed(sb, m.lat, 7); sb.append(',')
        fixed(sb, m.lon, 7); sb.append(',')
        num(sb, m.radiusM); sb.append(',')
        num(sb, m.heightDeltaM); sb.append(',')
        text(sb, m.geometry); sb.append(',')
        text(sb, m.note); sb.append(',')
        sb.append(if (m.deleted) '1' else '0')
    }

    /** Convenience single-line encoders (allocate; prefer the StringBuilder variants in loops). */
    @JvmStatic
    fun pointLine(p: PointEntity): String = StringBuilder(160).also { encodePoint(it, p) }.toString()

    @JvmStatic
    fun eventLine(e: EventEntity): String = StringBuilder(96).also { encodeEvent(it, e) }.toString()

    @JvmStatic
    fun deviceLine(d: DeviceEntity): String = StringBuilder(160).also { encodeDevice(it, d) }.toString()

    @JvmStatic
    fun mapEditLine(m: MapEditEntity): String = StringBuilder(160).also { encodeMapEdit(it, m) }.toString()

    @JvmStatic
    fun headerLine(deviceId: String, nickname: String, exportTimeMs: Long, appVersion: String): String =
        StringBuilder(96).also { encodeHeader(it, deviceId, nickname, exportTimeMs, appVersion) }.toString()

    // ------------------------------------------------------------------ decode

    /**
     * Parses one line. Never throws.
     * @return the record; [Record.Blank] for empty/comment lines; [Record.Unknown] for unknown types;
     *         `null` for a malformed ("bad") line.
     */
    @JvmStatic
    fun decode(line: String): Record? {
        try {
            var s = line
            if (s.isNotEmpty() && s[0] == '﻿') s = s.substring(1) // BOM
            s = s.trimEnd('\r', '\n', ' ')
            if (s.isEmpty() || s[0] == '#') return Record.Blank
            val f = split(s)
            if (f.isEmpty()) return Record.Blank
            return when (f[0]) {
                "P" -> decodePoint(f)
                "E" -> decodeEvent(f)
                "D" -> decodeDevice(f)
                "H" -> decodeHeader(f)
                "M" -> decodeMapEdit(f)
                else -> if (f[0].length in 1..4 && f[0].all { it.isLetterOrDigit() }) Record.Unknown(f[0]) else null
            }
        } catch (_: Throwable) {
            return null
        }
    }

    private fun decodePoint(f: List<String>): Record? {
        if (f.size < 6) return null
        val deviceId = f[1]
        val timeMs = f[2].toLongOrNull() ?: return null
        val lat = f[4].toDoubleOrNull() ?: return null
        val lon = f[5].toDoubleOrNull() ?: return null
        if (deviceId.isEmpty() || timeMs <= 0) return null
        if (lat.isNaN() || lon.isNaN() || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null
        return Record.Point(
            PointEntity(
                deviceId = deviceId,
                timeMs = timeMs,
                elapsedRealtimeNs = f[3].toLongOrNull() ?: 0L,
                lat = lat,
                lon = lon,
                alt = dbl(f, 6),
                mslAlt = dbl(f, 7),
                hAcc = dbl(f, 8),
                vAcc = dbl(f, 9),
                speed = dbl(f, 10),
                speedAcc = dbl(f, 11),
                bearing = dbl(f, 12),
                provider = str(f, 13),
                pressureHpa = dbl(f, 14),
                battery = str(f, 15).toIntOrNull(),
                isMock = bool(f, 16),
            )
        )
    }

    private fun decodeEvent(f: List<String>): Record? {
        if (f.size < 4) return null
        val timeMs = f[2].toLongOrNull() ?: return null
        if (f[1].isEmpty() || f[3].isEmpty() || timeMs <= 0) return null
        return Record.Event(EventEntity(deviceId = f[1], timeMs = timeMs, type = f[3], detail = str(f, 4)))
    }

    private fun decodeDevice(f: List<String>): Record? {
        if (f.size < 2 || f[1].isEmpty()) return null
        return Record.Device(
            DeviceEntity(
                deviceId = f[1],
                nickname = str(f, 2),
                avatarJson = str(f, 3),
                updatedMs = str(f, 4).toLongOrNull() ?: 0L,
            )
        )
    }

    private fun decodeHeader(f: List<String>): Record? {
        if (f.size < 2) return null
        val version = f[1].toIntOrNull() ?: return null
        return Record.Header(
            version = version,
            deviceId = str(f, 2),
            nickname = str(f, 3),
            exportTimeMs = str(f, 4).toLongOrNull() ?: 0L,
            appVersion = str(f, 5),
        )
    }

    private fun decodeMapEdit(f: List<String>): Record? {
        if (f.size < 7) return null
        val timeMs = f[3].toLongOrNull() ?: return null
        val lat = f[5].toDoubleOrNull() ?: return null
        val lon = f[6].toDoubleOrNull() ?: return null
        if (f[1].isEmpty() || f[2].isEmpty() || f[4].isEmpty()) return null
        if (lat.isNaN() || lon.isNaN() || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null
        return Record.MapEdit(
            MapEditEntity(
                editId = f[1],
                deviceId = f[2],
                timeMs = timeMs,
                kind = f[4],
                lat = lat,
                lon = lon,
                radiusM = dbl(f, 7),
                heightDeltaM = dbl(f, 8),
                geometry = str(f, 9),
                note = str(f, 10),
                deleted = bool(f, 11),
            )
        )
    }

    // ------------------------------------------------------------------ file name

    /** `skiin_<nickname>_<deviceIdShort>_<yyyyMMdd_HHmm>.csv.gz` (nickname must already be file-safe). */
    @JvmStatic
    fun exportFileName(fileSafeNickname: String, deviceIdShort: String, timeMs: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(timeMs))
        return "skiin_${fileSafeNickname}_${deviceIdShort}_$stamp$FILE_EXTENSION"
    }

    // ------------------------------------------------------------------ low level

    /** Splits one CSV line into fields, honouring RFC-4180 quotes. */
    @JvmStatic
    fun split(line: String): ArrayList<String> {
        val out = ArrayList<String>(18)
        val n = line.length
        var i = 0
        val sb = StringBuilder()
        while (true) {
            if (i < n && line[i] == '"') {
                // quoted field
                sb.setLength(0)
                i++
                while (i < n) {
                    val c = line[i]
                    if (c == '"') {
                        if (i + 1 < n && line[i + 1] == '"') {
                            sb.append('"'); i += 2
                        } else {
                            i++; break
                        }
                    } else {
                        sb.append(c); i++
                    }
                }
                // tolerate junk between closing quote and the comma
                while (i < n && line[i] != ',') {
                    sb.append(line[i]); i++
                }
                out.add(sb.toString())
            } else {
                val start = i
                while (i < n && line[i] != ',') i++
                out.add(line.substring(start, i))
            }
            if (i >= n) break
            i++ // skip comma
            if (i == n) {
                out.add(""); break
            }
        }
        return out
    }

    /** Appends a text field, quoting when needed; CR/LF become spaces. */
    @JvmStatic
    fun text(sb: StringBuilder, s: String?) {
        if (s.isNullOrEmpty()) return
        var needsQuote = false
        for (c in s) {
            if (c == ',' || c == '"' || c == '\n' || c == '\r') {
                needsQuote = true; break
            }
        }
        if (!needsQuote) {
            sb.append(s); return
        }
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\"\"")
                '\n', '\r' -> sb.append(' ')
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    private fun num(sb: StringBuilder, v: Double?) {
        if (v != null) fixed(sb, v, 3)
    }

    private val POW10 = longArrayOf(1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000)

    /**
     * Locale-independent fixed-point formatter: up to [decimals] (0..8) decimals, trailing zeros trimmed.
     * NaN / infinity are written as an empty field.
     */
    @JvmStatic
    fun fixed(sb: StringBuilder, v: Double, decimals: Int) {
        if (v.isNaN() || v.isInfinite()) return
        val a = Math.abs(v)
        if (a >= 1e10) {
            sb.append(v); return
        }
        val scale = POW10[decimals]
        val scaled = Math.round(a * scale)
        if (v < 0 && scaled != 0L) sb.append('-')
        sb.append(scaled / scale)
        var frac = scaled % scale
        if (frac == 0L) return
        sb.append('.')
        var div = scale / 10
        while (frac > 0 && div > 0) {
            sb.append(('0'.code + (frac / div).toInt()).toChar())
            frac %= div
            div /= 10
        }
    }

    private fun str(f: List<String>, i: Int): String = if (i < f.size) f[i] else ""

    private fun dbl(f: List<String>, i: Int): Double? {
        if (i >= f.size) return null
        val s = f[i]
        if (s.isEmpty()) return null
        val d = s.toDoubleOrNull() ?: return null
        return if (d.isNaN() || d.isInfinite()) null else d
    }

    private fun bool(f: List<String>, i: Int): Boolean {
        if (i >= f.size) return false
        val s = f[i]
        return s == "1" || s.equals("true", ignoreCase = true)
    }
}
