package app.skiin.core.transfer

import app.skiin.core.avatar.Avatar
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One day in an export file: the recording file's date, the site it was skied at and its recording time. */
data class ExportDay(val date: LocalDate, val site: String, val recordedMs: Long)

/** The table of contents of an export file. */
data class Manifest(
    val version: Int,
    val created: LocalDate,
    /** The version name of the app that wrote it. */
    val app: String,
    /** The version of the day-reading rules the summaries were computed with (spec 11: "גרסת החישוב"). */
    val rules: Int,
    val days: List<ExportDay>,
    /**
     * The figure of "הדמות שלי" as it was saved when the file was made (spec 05: "הדמות נכללת בגיבוי, בייצוא
     * ובייבוא"; spec 11: "בנוסף 9 ערכי הדמות"). Null when none was ever saved, and in a file written before the
     * figure was part of it.
     */
    val avatar: Avatar? = null,
    /** When [avatar] was saved, ms; 0 when the file does not say. An import keeps the later of the two saves. */
    val avatarMs: Long = 0L,
    /**
     * The hotel of each holiday, one a site (spec 11: "ונקודת המלון של כל חופשה"). Empty when none was marked, and
     * in a file written before the hotels were part of it.
     */
    val hotels: List<HotelPoint> = emptyList(),
) {
    val first: LocalDate? get() = days.minOfOrNull { it.date }
    val last: LocalDate? get() = days.maxOfOrNull { it.date }
}

/** Why a file could not be imported (spec 11's two messages). */
class TransferError(val kind: Kind) : Exception(kind.name) {
    enum class Kind {
        /** "הקובץ לא נקרא. לא שונה דבר": not an export of Ski-In, or broken. */
        Unreadable,
        /** "הקובץ נוצר בגרסה חדשה יותר. עדכן את האפליקציה ונסה שוב". */
        Newer,
    }
}

/**
 * The export file of spec 11 ("SkiIn-2026-12-25.skiin"). JSON is kept for maps, so this is a zip of text files:
 *
 * ```
 * skiin.txt              the table of contents, first in the zip; UTF-8 "key=value" lines:
 *   format=skiin-export
 *   version=1            a reader refuses a higher version ("נוצר בגרסה חדשה יותר")
 *   created=2026-12-25   the day the file was made
 *   app=2.0.0            the version name of the app that made it
 *   rules=1              the version of the day-reading rules
 *   avatar=1012345670    the nine values of the figure (Avatar.encode), only when one was saved
 *   avatar_t=<ms>        when that figure was saved: an import keeps the later save
 *   hotel=<site key>,<ms>,<place id>             one line per site with a marked hotel (Hotels): the place of the
 *                        site's map, and when it was marked; an import keeps the later marking
 *   day=2026-12-16,<site key>,<recording ms>     one line per day, oldest first
 * days/2026-12-16.csv    the raw recording file of that day, every line as recorded (core/rec/RecFormat.kt), without
 *                        the install's id and the first app's nickname (RecLines.scrub)
 * ```
 *
 * Keys a reader does not know are skipped, so a later version can add some without breaking this one. The two
 * avatar lines and the hotel lines were added that way: the version stayed 1, a file without them reads as "no
 * figure" and "no hotel", and an app from before them reads a file that has them. Nothing in the file names the
 * person, the phone or the account: the figure is no identifying detail (spec 05: it holds no name, picture or real age), and
 * the display name stays out (spec 11: it belongs to the account and comes back with it). The clean points, the
 * stories and the sums are not in it: the phone computes them again from the raw lines.
 */
object SkiinFile {
    const val MANIFEST = "skiin.txt"
    const val FORMAT = "skiin-export"
    private const val DAY_DIR = "days/"
    private val dayName = Regex("""^days/(\d{4}-\d{2}-\d{2})\.csv$""")

    /** "SkiIn-2026-12-25.skiin". */
    fun fileName(created: LocalDate): String = "${TransferRules.FILE_PREFIX}$created.${TransferRules.FILE_EXT}"

    fun manifestText(m: Manifest): String = buildString {
        append("format=").append(FORMAT).append('\n')
        append("version=").append(m.version).append('\n')
        append("created=").append(m.created).append('\n')
        append("app=").append(m.app.replace('\n', ' ')).append('\n')
        append("rules=").append(m.rules).append('\n')
        if (m.avatar != null) {
            append("avatar=").append(m.avatar.encode()).append('\n')
            append("avatar_t=").append(m.avatarMs.coerceAtLeast(0L)).append('\n')
        }
        for (h in Hotels.merge(emptyList(), m.hotels)) {
            Hotels.value(h)?.let { append(Hotels.KEY).append('=').append(it).append('\n') }
        }
        for (d in m.days.sortedBy { it.date }) {
            append("day=").append(d.date).append(',').append(d.site.replace(',', ' ').replace('\n', ' ')).append(',').append(d.recordedMs).append('\n')
        }
    }

    /** Reads a table of contents; throws [TransferError]. A version above [TransferRules.FORMAT_VERSION] is [TransferError.Kind.Newer]. */
    fun parseManifest(text: String): Manifest {
        val kv = ArrayList<Pair<String, String>>()
        for (raw in text.lineSequence()) {
            val line = raw.trimEnd('\r')
            val eq = line.indexOf('=')
            if (eq > 0) kv.add(line.substring(0, eq) to line.substring(eq + 1))
        }
        fun one(k: String) = kv.firstOrNull { it.first == k }?.second
        if (one("format") != FORMAT) throw TransferError(TransferError.Kind.Unreadable)
        val version = one("version")?.toIntOrNull() ?: throw TransferError(TransferError.Kind.Unreadable)
        if (version > TransferRules.FORMAT_VERSION) throw TransferError(TransferError.Kind.Newer)
        if (version < 1) throw TransferError(TransferError.Kind.Unreadable)
        val created = one("created")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: throw TransferError(TransferError.Kind.Unreadable)
        val days = kv.filter { it.first == "day" }.map { (_, v) ->
            val p = v.split(',')
            if (p.size < 3) throw TransferError(TransferError.Kind.Unreadable)
            val date = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: throw TransferError(TransferError.Kind.Unreadable)
            ExportDay(date, p[1], p[2].toLongOrNull()?.coerceAtLeast(0) ?: throw TransferError(TransferError.Kind.Unreadable))
        }
        if (days.map { it.date }.toSet().size != days.size) throw TransferError(TransferError.Kind.Unreadable)
        // A figure this reader cannot read (another version of its text) is "no figure", never a broken file: the ski
        // days are what the file is for. A value it does not know becomes its row's default (Avatar.decode).
        val avatar = Avatar.decode(one("avatar"))
        val avatarMs = if (avatar == null) 0L else one("avatar_t")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        // A hotel line this reader cannot read is skipped like a key it does not know, never a broken file.
        // No more than Hotels.MAX_HOTELS are taken, the ones of the sites of the file's days first: a file made with
        // hundreds of thousands of hotel lines must not fill the phone's storage.
        val hotels = Hotels.bound(
            Hotels.merge(emptyList(), kv.filter { it.first == Hotels.KEY }.mapNotNull { Hotels.parse(it.second) }),
            keep = days.mapTo(HashSet()) { it.site },
        )
        return Manifest(version, created, one("app") ?: "", one("rules")?.toIntOrNull() ?: 0, days, avatar, avatarMs, hotels)
    }

    /**
     * Writes the whole file to [out] (which is not closed). [lines] gives the recording lines of a day of the
     * manifest; [progress] is told after every day, with how many are done. [stop] is asked between days.
     */
    fun write(out: OutputStream, m: Manifest, lines: (LocalDate) -> Sequence<String>?, progress: (Int) -> Unit = {}, stop: () -> Boolean = { false }) {
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(MANIFEST))
        zip.write(manifestText(m).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        var done = 0
        for (d in m.days.sortedBy { it.date }) {
            if (stop()) break
            zip.putNextEntry(ZipEntry("$DAY_DIR${d.date}.csv"))
            val w = OutputStreamWriter(NoClose(zip), Charsets.UTF_8).buffered(64 * 1024)
            lines(d.date)?.forEach { line ->
                if (RecLines.isRecord(line)) {
                    w.write(RecLines.scrub(line))
                    w.write("\n")
                }
            }
            w.flush()
            zip.closeEntry()
            progress(++done)
        }
        zip.finish()
    }

    /** Only the table of contents of [input], for the question before an import. Throws [TransferError]. */
    fun readManifest(input: InputStream): Manifest {
        val zip = ZipInputStream(input.buffered())
        val first = nextEntry(zip) ?: throw TransferError(TransferError.Kind.Unreadable)
        if (first.name != MANIFEST) throw TransferError(TransferError.Kind.Unreadable)
        return parseManifest(readText(zip))
    }

    /**
     * Walks [input]: the table of contents, then [onDay] with each day of it and its lines, in file order. A day file
     * that is not in the table of contents is skipped; [stop] is asked between days. Throws [TransferError] when the
     * file is no export. A file that breaks between two days ends the walk there; one that breaks inside a day
     * throws an IOException out of the reading of its lines, and [onDay] must drop that day.
     */
    fun read(input: InputStream, onDay: (ExportDay, Sequence<String>) -> Unit, stop: () -> Boolean = { false }): Manifest {
        val zip = ZipInputStream(input.buffered())
        val first = nextEntry(zip) ?: throw TransferError(TransferError.Kind.Unreadable)
        if (first.name != MANIFEST) throw TransferError(TransferError.Kind.Unreadable)
        val m = parseManifest(readText(zip))
        val byDate = m.days.associateBy { it.date.toString() }
        while (!stop()) {
            val e = try { nextEntry(zip) } catch (_: TransferError) { null } ?: break
            val date = dayName.matchEntire(e.name)?.groupValues?.get(1) ?: continue
            val day = byDate[date] ?: continue
            val reader = BufferedReader(InputStreamReader(NoCloseIn(zip), Charsets.UTF_8), 64 * 1024)
            onDay(day, reader.lineSequence())
        }
        return m
    }

    private fun nextEntry(zip: ZipInputStream): ZipEntry? = try {
        zip.nextEntry
    } catch (e: java.io.IOException) {
        // ZipException, or the end of a cut file
        throw TransferError(TransferError.Kind.Unreadable)
    } catch (e: IllegalArgumentException) {
        // a name that is no valid UTF-8
        throw TransferError(TransferError.Kind.Unreadable)
    }

    private fun readText(zip: ZipInputStream): String {
        // by hand and not readNBytes, which Android has only from API 33
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MANIFEST_MAX) throw TransferError(TransferError.Kind.Unreadable)
            }
        } catch (e: java.io.IOException) {
            throw TransferError(TransferError.Kind.Unreadable)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Not in the spec: a table of contents longer than this is no export of this app (about 40 bytes a day). */
    private const val MANIFEST_MAX = 4 * 1024 * 1024

    /** Lets a writer on one zip entry be flushed without closing the zip. */
    private class NoClose(private val o: OutputStream) : OutputStream() {
        override fun write(b: Int) = o.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)
        override fun flush() = o.flush()
        override fun close() = o.flush()
    }

    /** Lets a reader of one zip entry be dropped without closing the zip. */
    private class NoCloseIn(private val i: InputStream) : InputStream() {
        override fun read(): Int = i.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = i.read(b, off, len)
        override fun close() {}
    }
}
