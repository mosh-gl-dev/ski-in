package app.skiin.map.edit

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.detectEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The photo preparation with Android's real image code (layoutlib, through Paparazzi's rule), on the eval photos of
 * data-sources/ai/photos: a real JPEG must come out as a JPEG within the server's limit, cut to the long edge.
 */
class EditPhotoPrepTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, environment = detectEnvironment().copy(compileSdkVersion = 34))

    private val photo = File("../../data-sources/ai/photos/board_b3_closed.jpg")

    @Test
    fun aRealJpegComesOutSmallAndWithoutItsExif() {
        assumeTrue(photo.isFile)
        val p = EditPhotoPrep.fromStreams { photo.inputStream() }
        assertNotNull("a real JPEG must be read", p)
        assertEquals("image/jpeg", p!!.photo.mediaType)
        assertTrue(p.photo.data.length <= EditConst.PHOTO_MAX_CHARS)
        val bytes = java.util.Base64.getDecoder().decode(p.photo.data)
        assertEquals(0xFF, bytes[0].toInt() and 0xFF)            // a JPEG
        assertEquals(0xD8, bytes[1].toInt() and 0xFF)
        // no EXIF segment (APP1 "Exif") in what leaves the phone
        assertTrue(String(bytes, Charsets.ISO_8859_1).indexOf("Exif\u0000") < 0)
    }

    /** A phone photo with a GPS position, a camera name and "rotate 90": upright, and none of its EXIF goes out. */
    @Test
    fun theGpsOfAPhoneJpegNeverLeavesAndItIsTurnedUpright() {
        val src = javaClass.getResourceAsStream("/edit/gps_rot90.jpg")!!.readBytes()
        assertTrue(String(src, Charsets.ISO_8859_1).contains("TestCam"))   // the source carries EXIF
        val p = EditPhotoPrep.fromStreams { src.inputStream() }!!
        val out = java.util.Base64.getDecoder().decode(p.photo.data)
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue(text.indexOf("Exif\u0000") < 0)
        assertTrue(!text.contains("TestCam"))
        val o = android.graphics.BitmapFactory.decodeByteArray(out, 0, out.size)
        assertEquals("900 x 600 turned by 90", 600, o.width)
        assertEquals(900, o.height)
    }

    /** A transparent PNG from the gallery goes out on white, not black, and says it was picked. */
    @Test
    fun aTransparentPngGoesOnWhite() {
        val b = android.graphics.Bitmap.createBitmap(40, 30, android.graphics.Bitmap.Config.ARGB_8888)   // all transparent
        val png = java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val p = EditPhotoPrep.fromStreams(fromGallery = true) { png.inputStream() }!!
        assertTrue(p.photo.fromGallery)
        val out = java.util.Base64.getDecoder().decode(p.photo.data)
        val o = android.graphics.BitmapFactory.decodeByteArray(out, 0, out.size)
        val c = o.getPixel(20, 15)
        assertTrue("white, got ${Integer.toHexString(c)}", android.graphics.Color.red(c) > 240 && android.graphics.Color.blue(c) > 240)
    }

    @Test
    fun notAnImageAndNoStreamAreNull() {
        assertNull(EditPhotoPrep.fromStreams { "not an image".byteInputStream() })
        assertNull(EditPhotoPrep.fromStreams { null })
    }
}
