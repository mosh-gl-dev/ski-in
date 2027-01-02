package app.skiin.community

import app.skiin.core.planner.ItemKind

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

    private fun u(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
}
