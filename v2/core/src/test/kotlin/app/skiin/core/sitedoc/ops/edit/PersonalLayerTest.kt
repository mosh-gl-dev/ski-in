package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@Suppress("UNCHECKED_CAST")
class PersonalLayerTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))
    private lateinit var dir: File
    private lateinit var file: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("personal").toFile()
        file = File(dir, EditConst.personalFileName(site))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun state(eff: JMap, id: String) = ((DocOps.objects(eff)[id] as Map<String, Any?>)["props"] as Map<String, Any?>)["state"]

    /** A batch resolved by propose on the layer as it is (what EditSession.accept stores). */
    private fun resolved(layer: PersonalLayer, b: JMap): JMap {
        val p = ops.propose(base, emptyList(), layer.batches(), b, ctx)
        assertTrue("propose ${b["batch"]}: ${p.errors}", p.ok)
        return p.batch!!
    }

    @Test
    fun appendListAndFold() {
        val layer = PersonalLayer(file, site)
        assertEquals(emptyList<Any>(), layer.batches())
        assertEquals("", layer.contentHash())
        layer.append(resolved(layer, batch("p-1", setOp("lift:b3", "state" to "closed"))))
        layer.append(resolved(layer, batch("p-2", setOp("lift:a1", "state" to "closed"))))
        assertEquals(listOf("p-1", "p-2"), layer.batches().map { it["batch"] })
        assertEquals(2, file.readLines().size)
        assertTrue("stored with res", layer.batches().all { it["res"] is List<*> })

        // a fresh reader sees the same
        val again = PersonalLayer(file, site)
        val (eff, rep) = again.fold(ops, base, ctx)
        assertEquals(listOf("p-1", "p-2"), rep.applied)
        assertEquals("closed", state(eff, "lift:b3"))
        assertEquals("closed", state(eff, "lift:a1"))

        try {
            layer.append(resolved(layer, batch("p-3", setOp("lift:b3", "state" to "open"))).also { it["batch"] = "p-1" })
            fail("a used batch id must be refused")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun undoAppendsRevertBatchesAndWalksBack() {
        val layer = PersonalLayer(file, site)
        assertNull("nothing to undo", layer.undoLast(ops, base, ctx, "p-u0"))
        layer.append(resolved(layer, batch("p-1", setOp("lift:b3", "state" to "closed"))))
        layer.append(resolved(layer, batch("p-2", setOp("lift:a1", "state" to "closed"))))

        val u1 = layer.undoLast(ops, base, ctx, "p-u1")
        assertNotNull(u1)
        assertTrue("${u1!!.errors}", u1.ok)
        assertEquals(3, file.readLines().size)                 // a line was added, none removed
        val rv = layer.batches().last()
        assertEquals("p-u1", rv["batch"])
        val op = (rv["ops"] as List<*>)[0] as Map<String, Any?>
        assertEquals("revert", op["op"])
        assertEquals("p-2", op["batch"])
        assertEquals("p-2", ((rv["res"] as List<*>)[0] as Map<String, Any?>)["target"])
        var (eff, rep) = layer.fold(ops, base, ctx)
        assertEquals(listOf("p-2"), rep.reverted)
        assertEquals("open", state(eff, "lift:a1"))
        assertEquals("closed", state(eff, "lift:b3"))

        // undo, undo walks back (revert 'prev' skips reverted batches and reverts)
        assertTrue(layer.undoLast(ops, base, ctx, "p-u2")!!.ok)
        val r2 = layer.fold(ops, base, ctx)
        eff = r2.first
        rep = r2.second
        assertEquals(setOf("p-1", "p-2"), rep.reverted.toSet())
        assertEquals("open", state(eff, "lift:b3"))
        assertEquals(4, file.readLines().size)
        assertNull("all undone", layer.undoLast(ops, base, ctx, "p-u3"))
    }

    @Test
    fun corruptLinesAreSkippedReportedAndKept() {
        val layer = PersonalLayer(file, site)
        layer.append(resolved(layer, batch("p-1", setOp("lift:b3", "state" to "closed"))))
        val good = file.readText()
        val other = DocJson.stringify(batch("p-x", setOp("lift:b3", "name" to "X")).also { it["site"] = "000000000000" })
        file.writeText(
            "{\"batch\": \"p-trunc\", \"ops\": [{\"op\": \"set\"\n" +           // a cut line
                good +
                "[1, 2]\n" +
                "\n" +
                "{\"ops\": []}\n" +
                other + "\n",
            Charsets.UTF_8,
        )
        val (eff, rep) = layer.fold(ops, base, ctx)
        assertEquals(listOf("p-1"), rep.applied)
        assertEquals("closed", state(eff, "lift:b3"))
        val broken = layer.broken()
        assertEquals(listOf(1, 3, 5, 6), broken.map { it.line })
        assertTrue(broken[0].reason, broken[0].reason.startsWith("not JSON"))
        assertEquals("not a JSON object", broken[1].reason)
        assertEquals("no batch id", broken[2].reason)
        assertTrue(broken[3].reason.contains("000000000000"))

        // a write keeps the broken lines verbatim (drops only blank lines) and adds the new one
        layer.append(resolved(layer, batch("p-2", setOp("lift:a1", "state" to "closed"))))
        val lines = file.readLines(Charsets.UTF_8)
        assertEquals(6, lines.size)
        assertTrue(lines[0].startsWith("{\"batch\": \"p-trunc\""))
        assertEquals("[1, 2]", lines[2])
        assertEquals(listOf("p-1", "p-2"), layer.batches().map { it["batch"] })
        assertEquals(4, layer.broken().size)
    }

    @Test
    fun writesAreAtomicAndChangesAreSeenByContent() {
        val layer = PersonalLayer(file, site)
        val tmp = File(file.absolutePath + ".tmp")
        tmp.writeText("garbage from a crash")                 // a half-written tmp of an earlier crash is ignored
        assertEquals(emptyList<Any>(), layer.batches())
        layer.append(resolved(layer, batch("p-1", setOp("lift:b3", "state" to "closed"))))
        assertFalse("the tmp file was renamed over the file", tmp.exists())
        assertTrue(file.readText().endsWith("\n"))
        val h1 = layer.contentHash()

        // a file pushed with the same mtime (adb push keeps the PC time) is still seen: content, not time
        val t = file.lastModified()
        val other = PersonalLayer(File(dir, "other.jsonl"), site)
        other.append(resolved(other, batch("p-9", setOp("lift:a1", "state" to "closed"))))
        file.writeBytes(File(dir, "other.jsonl").readBytes())
        file.setLastModified(t)
        assertTrue(layer.reloadIfChanged())
        assertEquals(listOf("p-9"), layer.batches().map { it["batch"] })
        assertTrue(h1 != layer.contentHash())
        assertFalse(layer.reloadIfChanged())

        file.delete()
        assertEquals(emptyList<Any>(), layer.batches())
    }

    @Test
    fun batchesOfAnotherBaseRevStillFoldWithOrphans() {
        val layer = PersonalLayer(file, site)
        // made on rev 1: a place added and then renamed, and a set on an object the new doc rev no longer has
        layer.append(resolved(layer, batch("p-1", setOp("lift:b3", "state" to "closed"))))
        layer.append(resolved(layer, batch("p-2", setOp("place:alpenhaus", "name" to "Alpenhaus 2"), setOp("lift:b10", "state" to "closed"))))

        // doc rev 2: lift:b10 is gone from the source
        val rev2 = DocJson.deepCopy(base)
        rev2["rev"] = 2L
        DocOps.objects(rev2).remove("lift:b10")
        val (eff, rep) = layer.fold(ops, rev2, ctx)
        assertEquals(listOf("p-1", "p-2"), rep.applied)
        assertEquals(1, rep.orphans.size)
        assertEquals("p-2", rep.orphans[0].batch)
        assertEquals(1, rep.orphans[0].op)
        assertEquals("UNKNOWN_ID", rep.orphans[0].code)
        assertEquals("personal", rep.orphans[0].layer)
        assertEquals("closed", state(eff, "lift:b3"))
        assertEquals("Alpenhaus 2", (DocOps.objects(eff)["place:alpenhaus"] as Map<String, Any?>)["name"])
    }
}
