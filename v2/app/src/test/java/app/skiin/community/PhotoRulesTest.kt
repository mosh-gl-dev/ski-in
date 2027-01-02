package app.skiin.community

import app.skiin.core.planner.AddDraft
import app.skiin.core.planner.AddField
import app.skiin.core.planner.AddRules
import app.skiin.core.planner.CommunityJson
import app.skiin.core.planner.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kind "תמונה" of "הוספת מידע" (spec 07): how many, what the form asks, what is read from the server. */
class PhotoRulesTest {
    @Test
    fun oneToFivePhotosInASend() {
        assertFalse(PhotoRules.canSend(ItemKind.PHOTO, 0))
        assertTrue(PhotoRules.canSend(ItemKind.PHOTO, 1))
        assertTrue(PhotoRules.canSend(ItemKind.PHOTO, 5))
        assertFalse(PhotoRules.canSend(ItemKind.PHOTO, 6))
        assertTrue(PhotoRules.canSend(ItemKind.TIP, 0))                  // the other kinds do not wait for a photo
        assertEquals(5, PhotoRules.room(0))
        assertEquals(1, PhotoRules.room(4))
        assertEquals(0, PhotoRules.room(5))
        assertEquals(0, PhotoRules.room(9))
        assertEquals(listOf("a", "b"), PhotoRules.fit(3, listOf("a", "b", "c", "d")))
        assertEquals(emptyList<String>(), PhotoRules.fit(5, listOf("a")))
    }

    @Test
    fun aPhotoNeedsNoTitleNoDetailAndNoPoint() {
        val d = AddDraft("s", ItemKind.PHOTO)
        assertTrue(AddRules.errors(d).isEmpty())
        assertEquals(listOf(AddField.NAME, AddField.POINT, AddField.DETAIL), AddRules.fields(ItemKind.PHOTO))
        // what is written is still checked like every title and detail
        assertTrue(AddField.NAME in AddRules.errors(d.copy(name = "ab")))
        assertTrue(AddField.DETAIL in AddRules.errors(d.copy(detail = "short")))
        assertTrue(AddRules.errors(d.copy(name = "The view", detail = "From the top of Idalp")).isEmpty())
        // a tip still needs its title
        assertTrue(AddField.NAME in AddRules.errors(AddDraft("s", ItemKind.TIP)))
    }

    @Test
    fun onlyOurPhotoPathsAreAsked() {
        val ok = "/v1/photos/0123456789abcdef0123456789abcdef.jpg"
        assertTrue(PhotoRules.isPhotoPath(ok))
        assertEquals("0123456789abcdef0123456789abcdef.jpg", PhotoRules.fileName(ok))
        for (bad in listOf("https://elsewhere.example/a.jpg", "/v1/photos/../me", "/v1/photos/0123.jpg", "$ok?x=1", "//host$ok", "")) {
            assertFalse(bad, PhotoRules.isPhotoPath(bad))
            assertNull(PhotoRules.fileName(bad))
        }
    }

    @Test
    fun whatAFailedPhotoMeans() {
        assertEquals(PhotoStep.QUEUE, PhotoRules.afterFail(0, "offline", 0))
        assertEquals(PhotoStep.NEED_NAME, PhotoRules.afterFail(409, "no_name", 0))
        assertEquals(PhotoStep.FAIL, PhotoRules.afterFail(429, "items_full", 0))
        assertEquals(PhotoStep.FAIL, PhotoRules.afterFail(500, "server", 0))
        // after the first photo went through the rest wait: the form is never left full with photos already sent
        assertEquals(PhotoStep.QUEUE, PhotoRules.afterFail(429, "items_full", 2))
        assertEquals(PhotoStep.QUEUE, PhotoRules.afterFail(503, "http_503", 1))
        assertEquals(PhotoStep.QUEUE, PhotoRules.afterFail(409, "no_name", 1))
        assertEquals(PhotoStep.SKIP, PhotoRules.afterFail(400, "photo_gps", 0))
        assertEquals(PhotoStep.SKIP, PhotoRules.afterFail(413, "photo_big", 3))
    }

    private fun seg(marker: Int, body: ByteArray): ByteArray =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body

    private val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val jfif = seg(0xE0, "JFIF".toByteArray() + ByteArray(10))
    private val rest = seg(0xDB, ByteArray(65)) + seg(0xC0, ByteArray(9)) + seg(0xDA, ByteArray(6)) + byteArrayOf(1, 2, 0xFF.toByte(), 0xD9.toByte())

    @Test
    fun aFileWithExifIsNotKeptForSending() {
        assertTrue(PhotoRules.clean(soi + jfif + rest))
        assertTrue(PhotoRules.clean(soi + rest))
        assertFalse(PhotoRules.clean(soi + jfif + seg(0xE1, "Exif".toByteArray() + ByteArray(20)) + rest))
        assertFalse(PhotoRules.clean(soi + seg(0xE1, "http://ns.adobe.com/xap/1.0/".toByteArray()) + jfif + rest))
        assertFalse(PhotoRules.clean(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(40)))
        assertFalse(PhotoRules.clean(ByteArray(0)))
        assertFalse(PhotoRules.clean(soi + jfif))                               // cut before the picture
        assertFalse(PhotoRules.clean(soi + jfif + seg(0xDB, ByteArray(PhotoRules.MAX_BYTES)) + rest))
    }

    @Test
    fun photosOfAPageAreReadApartFromItsItems() {
        val a = "/v1/photos/" + "a".repeat(32) + ".jpg"
        val page = CommunityJson.page(
            """{"site":"s","currency":"EUR","rev":"r","points":20,"pass":null,"items":[
            {"id":"t1","kind":"tip","name":"Early","detail":"Come before nine","price":null,"rating":null,"lat":null,"lon":null,"by":"Dana","female":true},
            {"id":"p1","kind":"photo","name":"The view","detail":"","price":null,"rating":null,"lat":null,"lon":null,"by":"Avi","female":false,"photo":"$a","w":1600,"h":1200},
            {"id":"p2","kind":"photo","name":"","detail":"","by":"Avi","female":false,"photo":"https://elsewhere.example/x.jpg","w":1,"h":1},
            {"id":"p3","kind":"photo","name":"","detail":"","by":"Avi","female":false,"photo":null}]}""",
        )
        assertEquals(listOf("t1"), page.items.map { it.id })                    // a photo is never an item of a part
        assertEquals(listOf("p1"), page.photos.map { it.id })                   // only a picture of our server
        val p = page.photos[0]
        assertEquals(listOf(a, "The view", "Avi"), listOf(p.url, p.title, p.by))
        assertEquals(1600 to 1200, p.width to p.height)
        assertFalse(p.pending)

        val b = "/v1/photos/" + "b".repeat(32) + ".jpg"
        val mine = """{"items":[
            {"id":"m1","site":"s","kind":"photo","name":"","detail":"","status":"review","points":0,"expect":20,"photo":"$b","w":800,"h":600,"batch":"x"},
            {"id":"m2","site":"other","kind":"photo","name":"","detail":"","status":"review","photo":"$b"},
            {"id":"m3","site":"s","kind":"photo","name":"","detail":"","status":"rejected","photo":null},
            {"id":"m4","site":"s","kind":"tip","name":"Mine","detail":"Ten letters at least","status":"review"}]}"""
        val photos = CommunityJson.minePendingPhotos(mine, "s")
        assertEquals(listOf("m1"), photos.map { it.id })
        assertTrue(photos[0].pending)
        val items = CommunityJson.minePending(mine, "s")
        assertEquals(listOf("m4"), items.map { it.id })
        val merged = page.withMine(items, photos)
        assertEquals(listOf("m1", "p1"), merged.photos.map { it.id })           // mine first, "בבדיקה"
        assertEquals(listOf("m4", "t1"), merged.items.map { it.id })
        // with nothing of mine the page is as it came, photos included
        assertEquals(listOf("p1"), page.withMine(emptyList()).photos.map { it.id })
        assertEquals(listOf("p1"), page.withMine(items).photos.map { it.id })
    }
}
