package app.skiin.community

import app.skiin.core.planner.AddDraft
import app.skiin.core.planner.AddPoint
import app.skiin.core.planner.ItemKind
import java.io.ByteArrayOutputStream

/** What sending goes on to after one photo of a send did not go through. */
enum class PhotoStep {
    /** This photo and the ones after it wait in the queue. */
    QUEUE,
    /** The account has no display name yet, and nothing was sent: the name is asked first. */
    NEED_NAME,
    /** Nothing was sent and nothing will be: the form stays full with the server's words. */
    FAIL,
    /** The server will not take this one (not a picture it accepts): the next is tried. */
    SKIP,
}

/**
 * The rules of the kind "תמונה" that need no phone (spec 07: "1 עד 5 תמונות בשליחה אחת"; "נתוני המיקום והמכשיר
 * שבקובץ נמחקים"), for the form and the tests.
 */
object PhotoRules {
    /** "תמונות בשליחה אחת: 1 עד 5" (spec 10, the constants table). */
    const val MAX_PHOTOS = 5

    /** The server's limit for one picture, bytes (community.py, PHOTO_MAX_BYTES). */
    const val MAX_BYTES = 600_000

    /**
     * The most photos that wait in the send queue at once: each is a file of up to 600 KB on the phone, and a queue
     * nobody empties (weeks without signal) must not grow without end. Four full sends.
     */
    const val MAX_QUEUED = 20

    /** Do [more] photos still fit into a queue that holds [queued]. */
    fun queueFits(queued: Int, more: Int): Boolean = more >= 0 && queued >= 0 && queued + more <= MAX_QUEUED

    /** The server's code of a send that found the queue full (only the phone gives it). */
    const val QUEUE_FULL = "queue_full"

    /** The long side of a small picture of the site page, and of the picture opened on the whole screen, px. */
    const val THUMB_EDGE = 480
    const val FULL_EDGE = 1600

    /**
     * The pictures kept decoded in memory, KB: the small ones of the page that is open (up to 2 MB of pixels each).
     * The recording runs in the same process, so this stays small and is emptied when the page closes.
     */
    const val MEMORY_KB = 16 * 1024

    /**
     * Is a picture decoded at [edge] kept in memory after it was shown. Only the small ones: a whole-screen picture
     * is up to 10 MB of pixels and is held by the screen that shows it, never after it.
     */
    fun keptInMemory(edge: Int): Boolean = edge <= THUMB_EDGE

    /** How many more photos the form takes when it holds [have]. */
    fun room(have: Int): Int = (MAX_PHOTOS - have).coerceIn(0, MAX_PHOTOS)

    /** The first of [picked] that still fit: a picker that returned more than it was asked for adds no sixth photo. */
    fun <T> fit(have: Int, picked: List<T>): List<T> = picked.take(room(have))

    /** "'שלח' כבוי כשאין אף תמונה": any other kind does not depend on photos. */
    fun canSend(kind: ItemKind, photos: Int): Boolean = kind != ItemKind.PHOTO || photos in 1..MAX_PHOTOS

    /** The path of a picture on our server, and nothing else: what the phone asks the server for is never an address from a body. */
    fun isPhotoPath(path: String): Boolean = PATH.matches(path)

    /** The name of the file the picture of [path] is kept under on the phone, or null when it is not a photo path. */
    fun fileName(path: String): String? = if (isPhotoPath(path)) path.substringAfterLast('/') else null

    private val PATH = Regex("/v1/photos/[0-9a-f]{32}\\.jpg")

    /**
     * What a failed photo means, by the HTTP status (0: not reached), the server's code and how many of this send
     * the server already took ([sent]). Once one was taken the send is never shown as failed: the form would stay
     * full and a second "שלח" would send the first photos again.
     */
    fun afterFail(status: Int, code: String, sent: Int): PhotoStep = when {
        status == 0 -> PhotoStep.QUEUE
        code == "no_name" -> if (sent == 0) PhotoStep.NEED_NAME else PhotoStep.QUEUE
        status == 429 || status >= 500 || status == 401 -> if (sent == 0) PhotoStep.FAIL else PhotoStep.QUEUE
        else -> PhotoStep.SKIP
    }

    /**
     * Is [jpeg] a JPEG within the server's limit that carries no Exif or XMP part (the part a position, a time and a
     * camera are written in). The photos of the form are encoded again from their pixels, so this holds for every
     * one of them; it is checked all the same before a photo is kept for sending, and the server checks again.
     */
    fun clean(jpeg: ByteArray): Boolean {
        val n = jpeg.size
        if (n < 4 || n > MAX_BYTES || u(jpeg, 0) != 0xFF || u(jpeg, 1) != 0xD8) return false
        var i = 2
        while (i + 4 <= n) {
            if (u(jpeg, i) != 0xFF) return false
            val m = u(jpeg, i + 1)
            if (m == 0xFF) { i++; continue }                  // a fill byte before a mark
            if (m == 0xE1) return false                       // Exif / XMP
            if (m == 0xDA) return true                        // the picture data starts: the notes come before it
            if (m == 0xD9 || m == 0xD8 || m in 0xD0..0xD7 || m == 0x00) return false
            val len = (u(jpeg, i + 2) shl 8) or u(jpeg, i + 3)
            if (len < 2) return false
            i += 2 + len
        }
        return false
    }

    /**
     * [jpeg] with nothing but its picture: the start mark, the tables, the frame header and the picture data up to
     * the first end mark. Every note is left out (Exif, XMP, comments, a second picture's index), and so is
     * whatever follows the end mark. Null when [jpeg] is not one whole JPEG.
     *
     * A phone that keeps "Ultra HDR" photos (Android 14 and later) encodes a picture it decoded from one as an
     * Ultra HDR file again: the usual picture, an XMP note and an index, and after the end mark a second small
     * picture (the gain map). The server takes one picture without notes, so such a file is cut back to its first
     * picture here; its pixels are not encoded a second time. The colour parts the server keeps too stay (the JFIF
     * header, an ICC profile, Adobe's mark).
     */
    fun pixelsOnly(jpeg: ByteArray): ByteArray? {
        val n = jpeg.size
        if (n < 4 || u(jpeg, 0) != 0xFF || u(jpeg, 1) != 0xD8) return null
        val out = ByteArrayOutputStream(n)
        out.write(jpeg, 0, 2)
        var i = 2
        var frame = false
        var scans = 0
        while (true) {
            if (i >= n || u(jpeg, i) != 0xFF) return null
            while (i < n && u(jpeg, i) == 0xFF) i++            // fill bytes before a mark
            if (i >= n) return null
            val m = u(jpeg, i)
            i++
            if (m == 0xD9) {                                   // the end of the first picture: nothing after it
                if (!frame || scans == 0) return null
                out.write(0xFF)
                out.write(0xD9)
                return out.toByteArray()
            }
            if (m == 0x00 || m == 0x01 || m == 0xD8 || m in 0xD0..0xD7 || i + 2 > n) return null
            val len = (u(jpeg, i) shl 8) or u(jpeg, i + 1)
            if (len < 2 || i + len > n) return null
            val keep = when {
                m == 0xE0 -> len == 16 && starts(jpeg, i + 2, JFIF)
                m == 0xEE -> len == 14 && starts(jpeg, i + 2, ADOBE)
                m == 0xE2 -> starts(jpeg, i + 2, ICC)
                m in 0xE0..0xEF || m == 0xFE -> false          // every other note, and comments
                else -> true                                   // the tables, the frame header, a scan's header
            }
            if (keep) {
                out.write(0xFF)
                out.write(m)
                out.write(jpeg, i, len)
            }
            i += len
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) frame = true
            if (m == 0xDA) {                                   // the picture data runs to the next real mark
                if (!frame) return null
                scans++
                var j = i
                while (true) {
                    while (j < n && u(jpeg, j) != 0xFF) j++
                    if (j + 1 >= n) return null
                    val next = u(jpeg, j + 1)
                    if (next == 0x00 || next in 0xD0..0xD7) j += 2 else if (next == 0xFF) j++ else break
                }
                out.write(jpeg, i, j - i)
                i = j
            }
        }
    }

    private val JFIF = byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0x00)
    private val ADOBE = byteArrayOf(0x41, 0x64, 0x6F, 0x62, 0x65)
    private val ICC = "ICC_PROFILE".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

    private fun starts(b: ByteArray, at: Int, word: ByteArray): Boolean {
        if (at + word.size > b.size) return false
        for (k in word.indices) if (b[at + k] != word[k]) return false
        return true
    }

    private fun u(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
}

/**
 * The form's draft as the text of a small file, so a form left for the camera is still there when Android ended
 * the app in the meantime (a phone with little memory): nine lines, each with its line breaks written out. The
 * choice "update this one" is not kept, as in the draft kept in memory: it goes with one send only.
 */
object DraftWire {
    private const val VERSION = "1"
    private const val TEXT_MAX = 4_000

    fun encode(d: AddDraft): String = listOf(
        VERSION, d.site, d.kind.key, d.name, d.detail, d.price, d.rating.toString(),
        d.point?.let { "${it.lat},${it.lon}" } ?: "", d.point?.near ?: "",
    ).joinToString("\n") { esc(it) }

    /** The draft of [text], or null when it is not one this version wrote. */
    fun decode(text: String): AddDraft? {
        val f = text.split('\n').map { unesc(it) }
        if (f.size != 9 || f[0] != VERSION || f[1].isEmpty()) return null
        val kind = ItemKind.of(f[2]) ?: return null
        val rating = f[6].toIntOrNull()?.takeIf { it in 0..5 } ?: return null
        val point = if (f[7].isEmpty()) null else {
            val lat = f[7].substringBefore(',').toDoubleOrNull()
            val lon = f[7].substringAfter(',', "").toDoubleOrNull()
            if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return null
            AddPoint(lat, lon, f[8].take(TEXT_MAX))
        }
        return AddDraft(f[1], kind, f[3].take(TEXT_MAX), f[4].take(TEXT_MAX), f[5].take(16), rating, point)
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String {
        if ('\\' !in s) return s
        val out = StringBuilder(s.length)
        var k = 0
        while (k < s.length) {
            val c = s[k]
            if (c == '\\' && k + 1 < s.length) {
                k++
                out.append(when (s[k]) { 'n' -> '\n'; 'r' -> '\r'; else -> s[k] })
            } else out.append(c)
            k++
        }
        return out.toString()
    }
}
