package app.skiin.io

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Prefs
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPOutputStream

/** Progress callback for export / import; called on the worker thread, at most a few times per second. */
fun interface IoProgress {
    /** @param done records processed so far; @param total expected total, or -1 if unknown */
    fun onProgress(done: Long, total: Long)
}

/**
 * Streams the whole local DB (header, devices, points, events, map edits) as gzip CSV in
 * `data.CsvFormat` line format. Handles 1M+ rows without OOM: pages with `pageAfter(afterId, limit)`
 * and writes through a buffered GZIPOutputStream.
 *
 * All functions are BLOCKING (call off the main thread) and never throw: failures are reported in
 * [Result.error]. A successful export logs an EXPORT event and sets Prefs.lastExportMs.
 *
 * Cancellation: interrupt the worker thread. The export stops at the next page boundary, the
 * partial file is deleted and [Result.error] is [ERROR_CANCELLED].
 *
 * Synthetic demo data (deviceId "demo") is never exported.
 *
 * No dependency on the ui package.
 */
object CsvExporter {

    /** [Result.error] value of an export that was cancelled by interrupting its thread. */
    const val ERROR_CANCELLED = "cancelled"

    private const val PAGE = 5000
    private const val PROGRESS_INTERVAL_MS = 200L
    private const val EXPORT_DIR = "exports"
    private const val DOWNLOADS_SUBDIR = "SkiIn"

    data class Result(
        /** The written file (null when writing to a caller-supplied stream or on failure). */
        val file: File? = null,
        val points: Long = 0,
        val events: Long = 0,
        val bytes: Long = 0,
        /** null = success */
        val error: String? = null,
    ) {
        val ok: Boolean get() = error == null
    }

    /** `skiin_<nickname>_<deviceIdShort>_<yyyyMMdd_HHmm>.csv.gz` for this device, now. */
    @JvmStatic
    fun fileName(context: Context): String = CsvFormat.exportFileName(
        DeviceIdentity.fileSafeNickname(context),
        DeviceIdentity.shortId(context),
        System.currentTimeMillis(),
    )

    /** Writes the gzip CSV to [out] (the stream is closed when done, also on failure). */
    @JvmStatic
    @JvmOverloads
    fun writeTo(context: Context, out: OutputStream, progress: IoProgress? = null): Result {
        val app = context.applicationContext
        val counting = CountingOutputStream(out)
        var points = 0L
        var events = 0L
        var error: String? = null
        var writer: BufferedWriter? = null
        try {
            val db = AppDatabase.get(app)
            val now = System.currentTimeMillis()
            val total = try {
                db.points().count() - db.points().deviceSummaries().filter { DeviceIdentity.isDemo(it.deviceId) }.sumOf { it.pointCount } + db.events().count()
            } catch (_: Throwable) {
                -1L
            }

            val w = BufferedWriter(
                OutputStreamWriter(
                    GZIPOutputStream(BufferedOutputStream(counting, 1 shl 16), 1 shl 15),
                    Charsets.UTF_8,
                ),
                1 shl 16,
            )
            writer = w
            val sb = StringBuilder(256)
            var lastProgress = 0L

            fun emit() {
                sb.append('\n')
                w.append(sb)
                sb.setLength(0)
            }

            fun tick(force: Boolean) {
                if (Thread.interrupted()) throw InterruptedIOException(ERROR_CANCELLED)
                if (progress == null) return
                val t = SystemClock.elapsedRealtime()
                if (force || t - lastProgress >= PROGRESS_INTERVAL_MS) {
                    lastProgress = t
                    try {
                        progress.onProgress(points + events, total)
                    } catch (_: Throwable) {
                    }
                }
            }

            // ---- header + human readable column legend (comment lines are ignored by the parser)
            val self = DeviceIdentity.self(app)
            CsvFormat.encodeHeader(sb, self.deviceId, self.nickname, now, appVersion(app))
            emit()
            w.append("# SkiIn export. Record type is the first column.\n")
            w.append("# D,deviceId,nickname,avatarJson,updatedMs\n")
            w.append("# P,deviceId,timeMs,elapsedRealtimeNs,lat,lon,alt,mslAlt,hAcc,vAcc,speed,speedAcc,bearing,provider,pressureHpa,battery,isMock\n")
            w.append("# E,deviceId,timeMs,type,detail\n")
            w.append("# M,editId,deviceId,timeMs,kind,lat,lon,radiusM,heightDeltaM,geometry,note,deleted\n")

            // ---- device identity cards (this device first, always present)
            CsvFormat.encodeDevice(sb, self)
            emit()
            for (d in db.devices().all()) {
                if (d.deviceId == self.deviceId || DeviceIdentity.isDemo(d.deviceId)) continue
                CsvFormat.encodeDevice(sb, d)
                emit()
            }
            tick(true)

            // ---- points
            var after = 0L
            while (true) {
                val page = db.points().pageAfter(after, PAGE)
                if (page.isEmpty()) break
                for (p in page) {
                    if (DeviceIdentity.isDemo(p.deviceId)) continue
                    CsvFormat.encodePoint(sb, p)
                    emit()
                    points++
                }
                after = page[page.size - 1].id
                tick(false)
            }

            // ---- events
            after = 0L
            while (true) {
                val page = db.events().pageAfter(after, PAGE)
                if (page.isEmpty()) break
                for (e in page) {
                    if (DeviceIdentity.isDemo(e.deviceId)) continue
                    CsvFormat.encodeEvent(sb, e)
                    emit()
                    events++
                }
                after = page[page.size - 1].id
                tick(false)
            }

            // ---- map edits (including withdrawn ones, so a withdrawal propagates)
            after = 0L
            while (true) {
                val page = db.mapEdits().pageAfter(after, PAGE)
                if (page.isEmpty()) break
                for (m in page) {
                    if (DeviceIdentity.isDemo(m.deviceId)) continue
                    CsvFormat.encodeMapEdit(sb, m)
                    emit()
                }
                after = page[page.size - 1].id
                tick(false)
            }

            w.append("# end points=").append(points.toString()).append(" events=").append(events.toString()).append('\n')
            w.flush()
            w.close() // finishes the gzip trailer; a failure here must fail the export
            writer = null
            tick(true)
        } catch (_: InterruptedIOException) {
            error = ERROR_CANCELLED
        } catch (_: InterruptedException) {
            error = ERROR_CANCELLED
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message ?: ""}"
        } finally {
            try {
                writer?.close()
            } catch (_: Throwable) {
            }
            try {
                out.close()
            } catch (_: Throwable) {
            }
        }

        if (error == null) {
            try {
                Prefs(app).lastExportMs = System.currentTimeMillis()
            } catch (_: Throwable) {
            }
            EventLog.log(app, EventType.EXPORT, "points=$points events=$events bytes=${counting.count}")
        } else if (error != ERROR_CANCELLED) {
            EventLog.log(app, EventType.ERROR, "export: $error")
        }
        return Result(file = null, points = points, events = events, bytes = counting.count, error = error)
    }

    /**
     * Exports to `cacheDir/exports/<fileName>` (the FileProvider path "exports"); old exports there are
     * deleted first. The data is written to a temporary ".part" file and renamed on success, so a
     * cancelled / failed export never leaves a truncated file behind.
     */
    @JvmStatic
    @JvmOverloads
    fun exportToCache(context: Context, progress: IoProgress? = null): Result {
        val app = context.applicationContext
        var tmp: File? = null
        try {
            val dir = File(app.cacheDir, EXPORT_DIR)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                return Result(error = "cannot create ${dir.path}")
            }
            dir.listFiles()?.forEach {
                try {
                    it.delete()
                } catch (_: Throwable) {
                }
            }
            val target = File(dir, fileName(app))
            val part = File(dir, target.name + ".part")
            tmp = part
            val res = writeTo(app, FileOutputStream(part), progress)
            if (!res.ok) {
                part.delete()
                return res
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.delete()
                return res.copy(error = "cannot rename export file")
            }
            return res.copy(file = target, bytes = target.length())
        } catch (t: Throwable) {
            try {
                tmp?.delete()
            } catch (_: Throwable) {
            }
            return Result(error = "${t.javaClass.simpleName}: ${t.message ?: ""}")
        }
    }

    /**
     * Copies an exported file to the public Downloads folder, sub folder "SkiIn" (MediaStore.Downloads
     * on API 29+, Environment.DIRECTORY_DOWNLOADS on older versions - the caller must hold
     * WRITE_EXTERNAL_STORAGE there).
     * @return the content/file Uri, or null on failure
     */
    @JvmStatic
    fun saveToDownloads(context: Context, file: File): Uri? {
        val app = context.applicationContext
        return try {
            if (!file.isFile) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToDownloadsQ(app, file) else saveToDownloadsLegacy(file)
        } catch (t: Throwable) {
            EventLog.error(app, "saveToDownloads", t)
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToDownloadsQ(app: Context, file: File): Uri? {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, CsvFormat.MIME_TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOADS_SUBDIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: return null
        try {
            val out = resolver.openOutputStream(uri) ?: throw java.io.IOException("openOutputStream returned null")
            out.use { o -> FileInputStream(file).use { i -> copy(i, o) } }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (t: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveToDownloadsLegacy(file: File): Uri? {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOADS_SUBDIR)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return null
        val target = File(dir, file.name)
        try {
            FileOutputStream(target).use { o -> FileInputStream(file).use { i -> copy(i, o) } }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        return Uri.fromFile(target)
    }

    /**
     * ACTION_SEND chooser intent for an exported file via FileProvider authority
     * "<applicationId>.fileprovider". Never throws; start it inside try/catch anyway
     * (ActivityNotFoundException).
     */
    @JvmStatic
    fun shareIntent(context: Context, file: File): Intent {
        val send = Intent(Intent.ACTION_SEND).setType(CsvFormat.MIME_TYPE)
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            send.putExtra(Intent.EXTRA_STREAM, uri)
            send.putExtra(Intent.EXTRA_SUBJECT, file.name)
            send.putExtra(Intent.EXTRA_TITLE, file.name)
            send.clipData = ClipData.newRawUri(file.name, uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (t: Throwable) {
            EventLog.error(context, "shareIntent", t)
        }
        return Intent.createChooser(send, file.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    // ------------------------------------------------------------------ helpers

    /** Version AND build id ("1.1 (77380e5+ 261212-1432)"): the header field is free text, old importers just keep it. */
    private fun appVersion(@Suppress("UNUSED_PARAMETER") context: Context): String = app.skiin.data.BuildInfo.full

    private fun copy(input: InputStream, output: OutputStream) {
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
        }
        output.flush()
    }

    /** Counts the compressed bytes that reach the underlying stream. */
    private class CountingOutputStream(private val out: OutputStream) : OutputStream() {
        @Volatile
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }

        override fun flush() = out.flush()

        override fun close() = out.close()
    }
}
