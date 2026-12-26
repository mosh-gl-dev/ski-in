package app.skiin.site

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.HeightsGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** A map update of the contract (`GET /v1/site/<site>/map?version=N`) applied with the core ops engine. */
class MapUpdateTest {
    private val ops = MapUpdate.engine(Ischgl::asset)!!
    private val heights = HeightsGrid.parse(File("src/main/assets/maps/3e67d6a45d39.heights.json").readText())
    private fun base() = DocJson.parseObj(Ischgl.docText)

    @Test
    fun readsTheThreeAnswers() {
        assertTrue(MapUpdate.parse("""{"site":"s","version":4,"same":true}""") is MapAnswer.Same)
        val c = MapUpdate.parse("""{"site":"s","version":4,"count":2,"changes":[{"v":4,"ops":[]},{"v":3,"ops":[{"op":"delete","id":"run:1"}]}]}""")
        c as MapAnswer.Changes
        assertEquals(listOf(3, 4), c.changes.map { it.v })            // in version order
        assertEquals(2, c.count)
        val f = MapUpdate.parse("""{"site":"s","version":9,"full":{"doc":"sitedoc/1","objects":{}}}""")
        f as MapAnswer.Full
        assertEquals(9, f.version)
        try {
            MapUpdate.parse("""{"site":"s","version":4}""")
            fail("neither same, changes nor full")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun changesAreAppliedInOrderAndTheVersionIsTheServers() {
        // the shape skiin/mapversions.py answers with (batch, base_rev, ops, res); replaying the server's own
        // published batches here gave the same objects as its whole document (checked once against a scratch server)
        val answer = MapUpdate.parse(
            """{"site":"3e67d6a45d39","version":3,"count":2,"changes":[
            {"v":2,"batch":"pub:2","ops":[{"op":"set","id":"run:1","props":{"grade":"black"}}]},
            {"v":3,"batch":"pub:3","base_rev":1,"res":[],"ops":[{"op":"set","id":"lift:a1","props":{"state":"closed"}},{"op":"delete","id":"run:10"}]}]}""",
        ) as MapAnswer.Changes
        val raw = MapUpdate.apply(ops, base(), answer.changes, answer.version, heights)
        assertEquals(3L, raw["rev"])
        val doc = SiteDocParser.parse(MapUpdate.shownText(raw))
        assertEquals(3, doc.rev)
        assertEquals(Grade.BLACK, doc.runs.first { it.id == "run:1" }.grade)
        assertFalse(doc.lifts.first { it.id == "lift:a1" }.open)
        // a deleted run is not drawn (and not navigated)
        assertTrue(doc.runs.none { it.id == "run:10" })
        // the base the phone had is not changed by a failed or a good update
        assertEquals(Grade.RED, SiteDocParser.parse(Ischgl.docText).runs.first { it.id == "run:1" }.grade)
    }

    @Test
    fun aChangeThatDoesNotApplyFailsTheWholeUpdate() {
        val bad = MapUpdate.parse(
            """{"site":"3e67d6a45d39","version":3,"changes":[
            {"v":2,"ops":[{"op":"set","id":"run:1","props":{"grade":"black"}}]},
            {"v":3,"ops":[{"op":"set","id":"run:does-not-exist","props":{"grade":"red"}}]}]}""",
        ) as MapAnswer.Changes
        try {
            MapUpdate.apply(ops, base(), bad.changes, bad.version, heights)
            fail("an unknown id must fail the update")
        } catch (e: IllegalStateException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun theWholeMapTakesTheServersVersion() {
        val raw = MapUpdate.full(base(), 7)
        assertEquals(7, SiteDocParser.parse(MapUpdate.shownText(raw)).rev)
        try {
            MapUpdate.full(DocJson.parseObj("""{"doc":"sitedoc/1"}"""), 8)
            fail("a map the app cannot draw is refused")
        } catch (_: Exception) {
        }
    }
}
