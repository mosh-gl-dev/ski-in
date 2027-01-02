package app.skiin.transfer

import android.content.Context
import app.skiin.core.transfer.ExportDay
import app.skiin.core.transfer.RecLines
import app.skiin.core.transfer.TransferRules
import app.skiin.data.History
import app.skiin.data.RecDelete
import app.skiin.data.RecFiles
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.ui.HistoryHub
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

/**
 * The ski days on this phone as export, import and backup see them: one recording file a day (data/RecFiles.kt),
 * its site from the processed days, its "זמן הקלטה". Blocking: call off the main thread. Nothing of a line is logged.
 */
class PhoneDays(ctx: Context) {
    private val app = ctx.applicationContext
    val dir: File = RecordingService.recDir(app)
    private val files = RecFiles(dir)
    private val prefs = TransferPrefs(app)

    /** The day's own file by name, size and time: changes whenever the file does (unlike RecFiles.stamp, no neighbours). */
    fun stamp(date: LocalDate): String = files.file(date)?.let { "${it.name}:${it.length()}:${it.lastModified()}" } ?: ""

    fun lines(date: LocalDate): Sequence<String>? = files.lines(date)

    /** Bytes of the day's file as it is on the phone. */
    fun bytes(date: LocalDate): Long = files.file(date)?.length() ?: 0

    /** The day being written by the recording right now: never replaced under it ("ההקלטה ממשיכה לפעול"). */
    fun busy(date: LocalDate): Boolean = RecState.status.value.running && date == LocalDate.now()

    /**
     * Every day that has a recording file, with its site when the processed days know it: what an incoming day is
     * compared with, so a day the phone holds is never added twice, ski day or not.
     */
    suspend fun all(): List<ExportDay> {
        val sites = settled().days.associate { it.date to it.site.key }
        val cache = prefs.recorded.toMutableMap()
        val out = files.dates().map { date ->
            val st = stamp(date)
            val known = cache[date]?.takeIf { it.substringBeforeLast('|') == st }?.substringAfterLast('|')?.toLongOrNull()
            val ms = known ?: recordedMs(date).also { cache[date] = "$st|$it" }
            ExportDay(date, sites[date].orEmpty(), ms)
        }
        prefs.recorded = cache.filterKeys { d -> out.any { it.date == d } }
        return out
    }

    /** "ימי גלישה": the days with at least one descent, what export and backup carry and what "החופשות שלי" counts. */
    suspend fun ski(): List<ExportDay> {
        val ski = settled().days.filter { it.skiDay }.map { it.date }.toSet()
        return all().filter { it.date in ski }
    }

    /** The processed days once the store is done with the files as they are now. */
    suspend fun settled(): History {
        val store = HistoryHub.store(app)
        store.refresh()
        // the pass starts on the store's own thread: give it a moment to mark itself busy
        delay(SETTLE_START_MS)
        return withTimeoutOrNull(SETTLE_MAX_MS) { store.state.first { it.loaded && !it.building } } ?: store.state.value
    }

    private fun recordedMs(date: LocalDate): Long = try {
        lines(date)?.let { RecLines.recordedMs(it) } ?: 0
    } catch (_: IOException) {
        0
    }

    /**
     * Writes an incoming copy of [date] beside the day's file, then puts it in its place when [accept] agrees with
     * its recording time. A copy cut in the middle (an IOException out of [lines]) leaves the phone as it was.
     * Returns true when the day was written.
     */
    fun write(date: LocalDate, lines: Sequence<String>, accept: (Long) -> Boolean): Boolean {
        dir.mkdirs()
        val tmp = File(dir, "$date$INCOMING")
        try {
            tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                for (line in lines) {
                    if (!RecLines.isRecord(line)) continue
                    w.write(line)
                    w.write("\n")
                }
            }
            val ms = tmp.bufferedReader(Charsets.UTF_8).useLines { RecLines.recordedMs(it) }
            if (!accept(ms)) {
                tmp.delete()
                return false
            }
            val target = File(dir, "$date.csv")
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("rename")
            }
            File(dir, "$date.csv.gz").delete()
            prefs.recorded = prefs.recorded + (date to "${stamp(date)}|$ms")
            return true
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * The day's lines as the backup keeps them: without the install's id (RecLines.scrub), gzip. Null when too big.
     * [first] goes before them when given: the hotel line of the day's site (Hotels.dayLine), which is no recording
     * line, so [write] and every reader of recordings drop it.
     */
    fun packed(date: LocalDate, first: String? = null): ByteArray? {
        val src = lines(date) ?: return null
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use { w ->
            if (first != null && !RecLines.isRecord(first)) {
                w.write(first)
                w.write("\n")
            }
            for (line in src) {
                if (!RecLines.isRecord(line)) continue
                w.write(RecLines.scrub(line))
                w.write("\n")
                if (out.size() > TransferRules.BACKUP_DAY_MAX_BYTES) return null
            }
        }
        return out.toByteArray()
    }

    /**
     * Deletes the recording of [date]: the user deleted the day or its holiday (spec 10, rule 13). True when no
     * recording of the day is left.
     */
    fun delete(date: LocalDate): Boolean = RecDelete.day(dir, date)

    /** The user deleted [date] here and the backup was not told yet: a restore or a sync does not write it back. */
    fun deleted(date: LocalDate): Boolean = date in prefs.deleted

    /** Deletes every recording file: the account is deleted (spec 11). */
    fun deleteAll() {
        dir.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
    }

    private companion object {
        /** Not matched by RecFiles, so a half-written copy is never read as a day. */
        const val INCOMING = ".csv.incoming"
        /** Not in the spec: how long a pass of the processed days may take before the result is shown anyway. */
        const val SETTLE_MAX_MS = 180_000L
        const val SETTLE_START_MS = 300L
    }
}
