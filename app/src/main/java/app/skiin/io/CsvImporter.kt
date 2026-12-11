package app.skiin.io

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.EventEntity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.PointEntity
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.io.Reader
import java.util.zip.GZIPInputStream

/**
 * Tolerant streaming importer for files written by [CsvExporter] on any device (gzip or plain CSV -
 * the gzip magic 0x1f 0x8b is sniffed). Parses with `data.CsvFormat.decode`, inserts with
 * INSERT OR IGNORE in batched transactions, so importing the same file twice is harmless.
 * 'D' records go through `AppDatabase.upsertDeviceIfNewer`, 'M' records through
 * `AppDatabase.upsertMapEditIfNewer`; the H header's deviceId/nickname also feeds upsertDeviceIfNewer.
 *
 * BLOCKING (call off the main thread); never throws: failures are reported in [Summary.error].
 * Everything read before a failure (truncated gzip, cancelled, ...) stays imported; the counters in
 * the summary are valid even when [Summary.error] is set.
 *
 * Cancellation: interrupt the worker thread; [Summary.error] is then [ERROR_CANCELLED].
 * A finished import logs an IMPORT event. No dependency on the ui package.
 */
object CsvImporter {

    /** [Summary.error] value of an import that was cancelled by interrupting its thread. */
    const val ERROR_CANCELLED = "cancelled"

    /** [Summary.error] value when the input does not look like a SkiIn export at all. */
    const val ERROR_NOT_SKIIN = "not a SkiIn export file"

    private const val BATCH = 2000
    private const val PROGRESS_INTERVAL_MS = 200L

    /** Longest accepted line (chars). Longer lines are skipped and counted as bad. */
    private const val MAX_LINE = 1 shl 20

    /** Give up when this many lines were read and not a single one was a valid record. */
    private const val GIVE_UP_BAD_LINES = 2000L

    data class Summary(
        /** New points inserted. */
        val inserted: Long = 0,
        /** Points that already existed (same deviceId + timeMs). */
        val duplicates: Long = 0,
        /** Lines that could not be parsed. */
        val badLines: Long = 0,
        /** New events inserted. */
        val events: Long = 0,
        /** Device identity cards seen. */
        val devices: Int = 0,
        /** Map edits inserted / updated. */
        val mapEdits: Long = 0,
        /** null = success (even if some lines were bad) */
        val error: String? = null,
    ) {
        val ok: Boolean get() = error == null

        operator fun plus(o: Summary) = Summary(
            inserted + o.inserted, duplicates + o.duplicates, badLines + o.badLines,
            events + o.events, devices + o.devices, mapEdits + o.mapEdits, error ?: o.error,
        )
    }

    /** Imports one stream (closed when done). [progress] reports lines processed (total = -1). */
    @JvmStatic
    @JvmOverloads
    fun importStream(context: Context, input: InputStream, progress: IoProgress? = null): Summary {
        val app = context.applicationContext
        val session = Session(app, progress)
        val summary = try {
            session.run(input)
        } catch (t: Throwable) {
            // Session.run catches everything itself; this is the last line of defence.
            Summary(error = "${t.javaClass.simpleName}: ${t.message ?: ""}")
        } finally {
            try {
                input.close()
            } catch (_: Throwable) {
            }
        }
        EventLog.log(
            app, EventType.IMPORT,
            "inserted=${summary.inserted} dup=${summary.duplicates} bad=${summary.badLines} " +
                "events=${summary.events} devices=${summary.devices} edits=${summary.mapEdits}" +
                (summary.error?.let { " error=$it" } ?: ""),
        )
        return summary
    }

    /** Imports one document picked with ACTION_OPEN_DOCUMENT. */
    @JvmStatic
    @JvmOverloads
    fun importUri(context: Context, uri: Uri, progress: IoProgress? = null): Summary {
        val app = context.applicationContext
        val input: InputStream? = try {
            app.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            return Summary(error = "${t.javaClass.simpleName}: ${t.message ?: ""}")
        }
        if (input == null) return Summary(error = "cannot open file")
        return importStream(app, input, progress)
    }

    // ------------------------------------------------------------------ implementation

    private class Session(private val app: Context, private val progress: IoProgress?) {
        private var inserted = 0L
        private var duplicates = 0L
        private var bad = 0L
        private var events = 0L
        private var devices = 0
        private var mapEdits = 0L
        private var good = 0L
        private var lines = 0L
        private var lastProgress = 0L

        private val points = ArrayList<PointEntity>(BATCH)
        private val eventBuf = ArrayList<EventEntity>(BATCH)

        fun run(input: InputStream): Summary {
            var error: String? = null
            val db: AppDatabase = try {
                AppDatabase.get(app)
            } catch (t: Throwable) {
                return Summary(error = "${t.javaClass.simpleName}: ${t.message ?: ""}")
            }
            try {
                val buffered = BufferedInputStream(input, 1 shl 16)
                buffered.mark(4)
                val b0 = buffered.read()
                val b1 = buffered.read()
                buffered.reset()
                val raw: InputStream =
                    if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(buffered, 1 shl 16) else buffered
                val reader = LineReader(InputStreamReader(raw, Charsets.UTF_8), MAX_LINE)

                while (true) {
                    val line = reader.next() ?: break
                    lines++
                    if (reader.tooLong) {
                        bad++
                    } else {
                        handle(db, line)
                    }
                    if (points.size >= BATCH) flushPoints(db)
                    if (eventBuf.size >= BATCH) flushEvents(db)
                    if ((lines and 0xFF) == 0L) {
                        if (Thread.interrupted()) throw InterruptedIOException(ERROR_CANCELLED)
                        if (good == 0L && bad >= GIVE_UP_BAD_LINES) {
                            error = ERROR_NOT_SKIIN
                            break
                        }
                        report(false)
                    }
                }
            } catch (_: InterruptedIOException) {
                error = ERROR_CANCELLED
            } catch (_: InterruptedException) {
                error = ERROR_CANCELLED
            } catch (t: Throwable) {
                // Typically a truncated / corrupt gzip stream: keep what was read so far.
                error = "${t.javaClass.simpleName}: ${t.message ?: ""}"
            }

            // Rows already parsed are valid: store them even after a read error or a cancel.
            try {
                flushPoints(db)
                flushEvents(db)
            } catch (t: Throwable) {
                if (error == null) error = "${t.javaClass.simpleName}: ${t.message ?: ""}"
            }
            if (error == null && good == 0L && bad > 0L) error = ERROR_NOT_SKIIN
            report(true)
            return Summary(inserted, duplicates, bad, events, devices, mapEdits, error)
        }

        private fun handle(db: AppDatabase, line: String) {
            when (val r = CsvFormat.decode(line)) {
                null -> bad++
                is CsvFormat.Record.Point -> {
                    points.add(r.point.copy(id = 0))
                    good++
                }
                is CsvFormat.Record.Event -> {
                    eventBuf.add(r.event.copy(id = 0))
                    good++
                }
                is CsvFormat.Record.Device -> {
                    good++
                    devices++
                    val d = r.device
                    db.upsertDeviceIfNewer(d.deviceId, d.nickname, d.avatarJson, d.updatedMs)
                }
                is CsvFormat.Record.Header -> {
                    good++
                    // updatedMs = 0: only fills in an unknown device, never beats a real 'D' card.
                    if (r.deviceId.isNotBlank()) db.upsertDeviceIfNewer(r.deviceId, r.nickname, "", 0L)
                }
                is CsvFormat.Record.MapEdit -> {
                    good++
                    if (db.upsertMapEditIfNewer(r.edit)) mapEdits++
                }
                is CsvFormat.Record.Unknown -> {
                    // record type from a newer app version: skip silently
                }
                CsvFormat.Record.Blank -> {
                }
            }
        }

        private fun flushPoints(db: AppDatabase) {
            if (points.isEmpty()) return
            val ids = db.points().insertAll(points)
            var ins = 0L
            for (id in ids) if (id != -1L) ins++
            inserted += ins
            duplicates += points.size - ins
            points.clear()
        }

        private fun flushEvents(db: AppDatabase) {
            if (eventBuf.isEmpty()) return
            val ids = db.events().insertAll(eventBuf)
            for (id in ids) if (id != -1L) events++
            eventBuf.clear()
        }

        private fun report(force: Boolean) {
            if (progress == null) return
            val t = SystemClock.elapsedRealtime()
            if (force || t - lastProgress >= PROGRESS_INTERVAL_MS) {
                lastProgress = t
                try {
                    progress.onProgress(lines, -1L)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Minimal '\n' line reader with a hard cap on the line length, so a binary / corrupt file without
     * line breaks cannot exhaust the heap (BufferedReader.readLine would). A trailing '\r' is left in
     * place; CsvFormat.decode trims it.
     */
    private class LineReader(private val reader: Reader, private val maxLen: Int) {
        private val buf = CharArray(1 shl 15)
        private var pos = 0
        private var len = 0
        private var eof = false
        private val sb = StringBuilder(256)

        /** True when the line returned by the last [next] call was longer than maxLen (and truncated). */
        var tooLong = false
            private set

        /** @return the next line without its terminator, or null at end of input */
        fun next(): String? {
            sb.setLength(0)
            tooLong = false
            var consumed = false
            while (true) {
                if (pos >= len) {
                    if (eof) break
                    val n = reader.read(buf, 0, buf.size)
                    if (n < 0) {
                        eof = true
                        break
                    }
                    pos = 0
                    len = n
                    if (n == 0) continue
                }
                var i = pos
                while (i < len && buf[i] != '\n') i++
                val chunk = i - pos
                if (chunk > 0) {
                    consumed = true
                    val room = maxLen - sb.length
                    if (chunk > room) {
                        tooLong = true
                        if (room > 0) sb.append(buf, pos, room)
                    } else {
                        sb.append(buf, pos, chunk)
                    }
                }
                if (i < len) {
                    pos = i + 1
                    return sb.toString()
                }
                pos = len
            }
            return if (consumed) sb.toString() else null
        }
    }
}
