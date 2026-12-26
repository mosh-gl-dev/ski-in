package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.renderChecked
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/**
 * End to end against the real PC harness in dry mode (`edit_harness.py serve --dry`): the smoke sentences of
 * data-sources/ai/ischgl_smoke.jsonl go out with their fixture as the phone would send it, the recorded answers come
 * back, the phone validates them itself, accepts, and the folded doc is read by SiteDocParser.
 * Skipped when Python or the harness is missing.
 */
@Suppress("UNCHECKED_CAST")
class EditHarnessE2ETest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)
    private var proc: Process? = null
    private var port = 0
    private lateinit var dir: File
    private lateinit var log: File
    private val cases = HashMap<String, JMap>()

    @Before
    fun startHarness() {
        assumeNotNull(Py.exe)
        assumeTrue(Fixtures.file("tools/ai/edit_harness.py") != null && Fixtures.file("data-sources/ai/dry_responses.jsonl") != null)
        val smoke = Fixtures.file("data-sources/ai/ischgl_smoke.jsonl")
        assumeNotNull(smoke)
        for (l in smoke!!.readLines(Charsets.UTF_8)) if (l.isNotBlank() && !l.trimStart().startsWith("//")) {
            val c = DocJson.parseObj(l)
            cases[c["id"] as String] = c
        }
        dir = Files.createTempDirectory("e2e").toFile()
        log = File(dir, "harness.log")
        port = Py.freePort()
        proc = ProcessBuilder(Py.exe, "-I", "-X", "utf8", "tools/ai/edit_harness.py", "serve", "--port", "$port", "--dry")
            .directory(Fixtures.root).redirectErrorStream(true).redirectOutput(log).start()
        val client = EditClient("http://127.0.0.1:$port")
        val t0 = System.currentTimeMillis()
        while (client.health() !is Health.Up) {
            if (!proc!!.isAlive) throw AssertionError("harness exited: ${log.readText()}")
            if (System.currentTimeMillis() - t0 > 30_000) throw AssertionError("harness did not come up: ${log.readText()}")
            Thread.sleep(150)
        }
    }

    @After
    fun stopHarness() {
        proc?.let { p ->
            p.destroy()
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        }
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun pt(v: Any?): Pt? = (v as? List<*>)?.let { Pt((it[0] as Number).toDouble(), (it[1] as Number).toDouble()) }

    /** The fixture of a smoke case as the screen would give it (center = the focus point when there is no finger). */
    private fun ctxOf(id: String): EditContext {
        val f = cases.getValue(id)["ctx"] as Map<String, Any?>
        return EditContext(
            focus = pt(f["finger"]) ?: pt(f["center"]), me = pt(f["me"]),
            spanM = (f["span_m"] as? Number)?.toDouble() ?: 600.0, headingDeg = (f["heading_deg"] as? Number)?.toDouble() ?: 0.0,
            selected = f["selected"] as? String,
        )
    }

    private fun say(s: EditSession, id: String): EditResult = s.say(cases.getValue(id)["say"] as String, ctxOf(id))

    private fun applied(s: EditSession, id: String): EditProposal {
        val r = say(s, id)
        assertTrue("$id: $r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
        return (r as EditResult.Applied).proposal
    }

    private fun accept(s: EditSession): FoldedDoc {
        val st = s.accept()
        assertTrue("$st ${(st as? EditStep.NotDone)?.errors}", st is EditStep.Done)
        return (st as EditStep.Done).doc
    }

    @Test
    fun smokeSentencesEndToEnd() {
        // batch ids: the recorded follow-up s05 names the place s04 made through its batch id (MINT:smoke-s04...:n1)
        val ids = ArrayDeque<String>()
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, EditConst.personalFileName(site)), site),
            EditClient("http://127.0.0.1:$port"), { ids.removeFirstOrNull() ?: "p-e2e-${System.nanoTime()}" })

        ids.add("smoke-s01_rename_b3")
        val p1 = applied(s, "s01_rename_b3")
        assertEquals(listOf("B3 Idjochbahn ייקרא \"Idjoch Express\""), p1.summaryHe)
        accept(s)

        ids.add("smoke-s02_recolour_b3")                        // the harness retried after a Hebrew colour word
        val p2 = applied(s, "s02_recolour_b3")
        assertEquals(listOf("B3 Idjoch Express: צבע כחול"), p2.summaryHe)
        accept(s)

        ids.add("smoke-s09_close_a1")
        assertEquals(listOf("A1 Silvrettabahn ייסגר"), applied(s, "s09_close_a1").summaryHe)
        accept(s)

        ids.add("smoke-s06_delete_b10")
        assertTrue(applied(s, "s06_delete_b10").summaryHe.single().endsWith("יימחק מהמפה"))
        accept(s)

        ids.add("smoke-s04_add_food_under_a1")
        val p4 = applied(s, "s04_add_food_under_a1")
        val hut = p4.focus.single()
        assertTrue(hut, hut.startsWith("u:"))
        assertEquals(DocOps.mint("smoke-s04_add_food_under_a1", "n1"), hut)
        assertTrue(p4.summaryHe.single(), p4.summaryHe.single().startsWith("חדש במפה: מסעדה"))
        val d4 = accept(s)
        val at4 = (DocOps.objects(d4.effective)[hut] as Map<String, Any?>)["at"] as List<*>

        ids.add("smoke-s05_followup_higher")                    // "a bit higher": the focus of the last turn
        val p5 = applied(s, "s05_followup_higher")
        assertEquals(listOf("GEOM"), p5.diff.filterValues { it.isNotEmpty() }.keys.toList())
        val d5 = accept(s)
        val at5 = (DocOps.objects(d5.effective)[hut] as Map<String, Any?>)["at"] as List<*>
        val moved = hypot((at5[0] as Long - at4[0] as Long).toDouble(), (at5[1] as Long - at4[1] as Long).toDouble())
        assertTrue("moved $moved m", moved in 5.0..45.0)
        assertTrue("uphill", heights!!.at((at5[0] as Long).toDouble(), (at5[1] as Long).toDouble()) >
            heights.at((at4[0] as Long).toDouble(), (at4[1] as Long).toDouble()))

        // the must-ask and the must-reject (river: the validator retry ends in no ops)
        val ask = say(s, "s07_ask_idalp")
        assertTrue("$ask", ask is EditResult.Ask && "lift:b3" in ask.options)
        val river = say(s, "s08_reject_river")
        assertTrue("$river", river is EditResult.Noop && river.replyHe.isNotBlank())
        assertNull(s.pending)

        // the folded doc, as MapStore will read it
        val doc = SiteDocParser.parse(s.current().json)
        val b3 = doc.lifts.first { it.id == "lift:b3" }
        assertEquals("Idjoch Express", b3.name)
        assertTrue(doc.lifts.first { it.id == "lift:b3" }.open)
        assertFalse("A1 closed", doc.lifts.first { it.id == "lift:a1" }.open)
        assertNull("B10 deleted", doc.lifts.firstOrNull { it.id == "lift:b10" })
        val place = doc.places.firstOrNull { it.id == hut }
        assertNotNull("the new food place is drawn", place)
        assertEquals("food", place!!.kind)
        assertEquals((at5[0] as Long).toInt(), place.e)
        val eff = s.current().effective
        assertEquals("#1e63c6", ((DocOps.objects(eff)["lift:b3"] as Map<String, Any?>)["props"] as Map<String, Any?>)["colour"])
        assertTrue(renderChecked(eff).dropped.isEmpty())
        assertEquals(6, s.layer.batches().size)

        // a proposal rejected: nothing stored; the harness hears the phone's layer on the next turn
        ids.add("p-e2e-reject")
        val p12 = applied(s, "s12_en_food_top_b3")
        assertTrue(p12.summaryHe.single().startsWith("חדש במפה: מסעדה"))
        assertTrue(s.reject() is EditStep.Done)
        assertEquals(6, s.layer.batches().size)

        // after a rejected turn the server and the phone still agree on the doc
        ids.add("p-e2e-again")
        val pc = s.say("תסמן שהסילברטה-באן סגורה", ctxOf("s09_close_a1"))
        // A1 is closed already: the dry answer sets it again, a valid batch with no visible change
        assertTrue("$pc", pc is EditResult.Applied)
        assertTrue((pc as EditResult.Applied).proposal.diff.values.all { it.isEmpty() })
        s.reject()

        // undo twice: the nudge, then the hut itself (revert batches appended, lines never removed)
        val u1 = s.undo()
        assertTrue("$u1", u1 is EditStep.Done)
        assertEquals(7, s.layer.batches().size)
        val back = (DocOps.objects((u1 as EditStep.Done).doc.effective)[hut] as Map<String, Any?>)["at"]
        assertEquals(at4, back)
        val u2 = s.undo() as EditStep.Done
        assertEquals(listOf("יוסר מהמפה: מסעדה"), u2.summaryHe)
        assertNull(SiteDocParser.parse(u2.doc.json).places.firstOrNull { it.id == hut })
        assertEquals(8, s.layer.batches().size)

        // a fresh session on the same file folds to the same doc (what the app does on start)
        val again = EditSession(site, ops, base, heights, PersonalLayer(s.layer.file, site), EditClient("http://127.0.0.1:$port"))
        assertEquals(s.current().json, again.current().json)
        assertTrue(again.current().report.orphans.isEmpty())
        assertTrue(again.current().warningsHe.isEmpty())
    }

    @Test
    fun unknownSentenceInDryModeIsAnAsk() {
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, "x.jsonl"), site), EditClient("http://127.0.0.1:$port"))
        val r = s.say("משפט שאין לו תשובה מוקלטת", EditContext(focus = Pt(-1308.0, 1259.0)))
        assertTrue("$r", r is EditResult.Ask)
    }

    @Test
    fun unreachableAfterTheHarnessStops() {
        proc!!.destroy()
        proc!!.waitFor(5, TimeUnit.SECONDS)
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, "y.jsonl"), site), EditClient("http://127.0.0.1:$port"))
        val r = s.say("תסגור את B3", EditContext(focus = Pt(-1308.0, 1259.0)))
        assertEquals(Unreach.NO_SERVER, (r as EditResult.Unreachable).why)
    }

    /** Stage 12 from a photo: a real JPEG with no words goes as "(תמונה)"; the harness takes it, the phone validates. */
    @Test
    fun photoWithoutWordsEndToEnd() {
        val jpg = Fixtures.file("data-sources/ai/photos/board_b3_closed.jpg")
        assumeNotNull(jpg)
        val photo = EditPhoto("image/jpeg", java.util.Base64.getEncoder().encodeToString(jpg!!.readBytes()))
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, EditConst.personalFileName(site)), site),
            EditClient("http://127.0.0.1:$port"))
        val r = s.say("  ", EditContext(focus = Pt(-1900.0, 1600.0), me = Pt(-1985.0, 1530.0), spanM = 1500.0), photo)
        assertTrue("$r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
        assertEquals(listOf("B3 Idjochbahn ייסגר"), (r as EditResult.Applied).proposal.summaryHe)
        val doc = accept(s)
        assertNotNull(SiteDocParser.parse(doc.json))
        val b3 = (DocOps.objects(doc.effective)["lift:b3"] as Map<String, Any?>)["props"] as Map<String, Any?>
        assertEquals("closed", b3["state"])
        assertEquals(EditConst.PHOTO_SAY, (PersonalLayer(File(dir, EditConst.personalFileName(site)), site).batches().last()["req"]))
    }

    /** No words and no photo is still nothing to send. */
    @Test
    fun emptyWithoutPhotoIsNoop() {
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, EditConst.personalFileName(site)), site),
            EditClient("http://127.0.0.1:$port"))
        assertTrue(s.say(" ", EditContext()) is EditResult.Noop)
    }
}
