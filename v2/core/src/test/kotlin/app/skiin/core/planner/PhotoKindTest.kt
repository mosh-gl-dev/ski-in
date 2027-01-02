package app.skiin.core.planner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kind "תמונה" (spec 07): what its form asks for, and how the photos of a page are read apart from its items. */
class PhotoKindTest {
    @Test
    fun titleDetailAndPointAreOptional() {
        assertEquals(ItemKind.PHOTO, ItemKind.of("photo"))
        assertTrue(ItemKind.PHOTO.titleOptional)
        assertFalse(ItemKind.PHOTO.named || ItemKind.PHOTO.needsPoint || ItemKind.PHOTO.needsDetail || ItemKind.PHOTO.hasPrice)
        val d = AddDraft("s", ItemKind.PHOTO)
        assertTrue(AddRules.canSend(d))
        assertEquals(AddError.TITLE_LENGTH, AddRules.errors(d.copy(name = "ab"))[AddField.NAME])
        assertEquals(AddError.DETAIL_LENGTH, AddRules.errors(d.copy(detail = "short"))[AddField.DETAIL])
        // only a photo may go without a title
        for (k in ItemKind.entries) if (k != ItemKind.PHOTO && !k.named) {
            assertEquals(k.key, AddError.TITLE_LENGTH, AddRules.errors(AddDraft("s", k))[AddField.NAME])
        }
    }

    @Test
    fun aPhotoIsNeverAnItemOfAPart() {
        val url = "/v1/photos/" + "0f".repeat(16) + ".jpg"
        val page = CommunityJson.page(
            """{"site":"s","currency":null,"rev":"r","points":20,"pass":null,"items":[
            {"id":"f1","kind":"food","name":"Hut","detail":"","price":20,"rating":4,"lat":47.0,"lon":10.3,"by":"Dana","female":true},
            {"id":"p1","kind":"photo","name":"","detail":"","by":"Avi","female":false,"photo":"$url","w":1600,"h":900},
            {"id":"p2","kind":"photo","name":"","detail":"","by":"Avi","female":false,"photo":"http://other.example$url"}]}""",
        )
        assertEquals(listOf("f1"), page.items.map { it.id })
        assertEquals(listOf("p1"), page.photos.map { it.id })
        assertEquals(url, page.photos[0].url)
        // a photo that waits in the send queue has no picture yet: it is not laid on the page as an item
        val queued = CommunityItem("q:1", ItemKind.PHOTO, "", "", null, null, null, null, "", false, pending = true)
        val merged = page.withMine(listOf(queued))
        assertEquals(listOf("f1"), merged.items.map { it.id })
        assertEquals(listOf("p1"), merged.photos.map { it.id })
        assertEquals(1, PlannerRulesProbe.sourceItems(merged))
    }
}

/** What the planner counts as its sources: the items of the page, and so never a photo. */
private object PlannerRulesProbe {
    fun sourceItems(page: CommunityPage): Int = page.items.count { !it.pending && it.kind != ItemKind.FIX }
}
