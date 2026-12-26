package app.skiin.core.sitedoc.ops.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditPhotoTest {
    private val ctx = EditContext()

    @Test
    fun goesOutAsPhotoField() {
        val p = EditPhoto("image/jpeg", "QUJD")
        val j = EditRequest("s", 1, "(תמונה)", ctx, "b1", photo = p).json()
        assertEquals(mapOf("media_type" to "image/jpeg", "data" to "QUJD"), j["photo"])
        assertFalse(EditRequest("s", 1, "x", ctx, "b1").json().containsKey("photo"))
    }

    @Test
    fun neverPrintsTheBytes() {
        val p = EditPhoto("image/jpeg", "SECRETBYTES")
        assertFalse(p.toString().contains("SECRET"))
        assertFalse(EditRequest("s", 1, "x", ctx, "b1", photo = p).toString().contains("SECRET"))
    }

    @Test
    fun limits() {
        assertTrue(runCatching { EditPhoto("image/gif", "QUJD") }.isFailure)
        assertTrue(runCatching { EditPhoto("image/jpeg", "") }.isFailure)
        assertTrue(runCatching { EditPhoto("image/jpeg", "A".repeat(EditConst.PHOTO_MAX_CHARS + 1)) }.isFailure)
        assertTrue(runCatching { EditPhoto("image/jpeg", "A".repeat(EditConst.PHOTO_MAX_CHARS)) }.isSuccess)
    }
}
