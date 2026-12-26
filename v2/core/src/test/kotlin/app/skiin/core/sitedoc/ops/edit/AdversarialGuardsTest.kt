package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adversarial review of core/sitedoc/ops/edit (2026-12-25): the attacks that the code already withstands. These
 * pass; they stay as regression guards. The findings (failing) are in AdversarialEditTest.
 */
@Suppress("UNCHECKED_CAST")
class AdversarialGuardsTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)
    private lateinit var server: HttpServer
    private lateinit var dir: File
    @Volatile private var next: String = "{}"
    private val bodies = Collections.synchronizedList(ArrayList<String>())
    private val flip = AtomicInteger()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("guards").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            bodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val b = (if (next == "FLIP") flipAnswer() else next).toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private val url get() = "http://127.0.0.1:${server.address.port}"
    private val ctx = EditContext(focus = Pt(-1308.0, 1259.0), me = Pt(-1200.4, 1100.6), selected = "lift:b3")

    private fun session(file: File = File(dir, "p.jsonl"), ids: () -> String = run { var n = 0; { "g-${++n}" } }) =
        EditSession(site, ops, base, heights, PersonalLayer(file, site), EditClient(url), ids)

    private fun setDense(id: String, k: String, v: String): JMap = linkedMapOf("op" to "set", "id" to id,
        "props" to listOf(linkedMapOf("k" to k, "v" to v)), "because" to "")

    private fun anchor(ref: Any?, offM: Any? = 0L, amount: String = "none", dir: String = "none"): JMap = linkedMapOf("ref" to ref,
        "where" to "point", "t" to 0.5, "side" to "none", "to" to "", "offset" to linkedMapOf("dir" to dir, "amount" to amount, "m" to offM))

    private fun applied(opsList: Any?, extra: Map<String, Any?> = emptyMap(), batchExtra: Map<String, Any?> = emptyMap()): String =
        DocJson.stringify(linkedMapOf<String, Any?>("ok" to true, "kind" to "applied", "model" to "m", "reply_he" to "", "ask" to null,
            "focus" to emptyList<Any?>(), "batch" to (linkedMapOf<String, Any?>("ops" to opsList) + batchExtra)) + extra)

    private fun flipAnswer(): String = applied(listOf(setDense("lift:b3", "state", if (flip.incrementAndGet() % 2 == 0) "open" else "closed")))

    /** Malformed, hostile or geometry-writing answers: never Applied, never an exception, nothing stored. */
    @Test
    fun hostileAnswersNeverApply() {
        val s = session()
        val cases = linkedMapOf(
            "geometry field in an op" to applied(listOf(setDense("lift:b3", "state", "closed") + ("line" to listOf(listOf(0, 0), listOf(9000, 9000))))),
            "coordinates as an anchor ref" to applied(listOf(linkedMapOf("op" to "add", "tmp" to "n1", "kind" to "place",
                "props" to emptyList<Any?>(), "at" to anchor(listOf(5000, 5000)), "because" to ""))),
            "huge offset" to applied(listOf(linkedMapOf("op" to "move", "id" to "place:alpenhaus", "to" to anchor("place:alpenhaus", 1e9, "m", "north"), "because" to ""))),
            "NaN offset" to applied(listOf(linkedMapOf("op" to "move", "id" to "place:alpenhaus", "to" to anchor("place:alpenhaus", Double.NaN, "m", "north"), "because" to ""))),
            "move 3 km" to applied(listOf(linkedMapOf("op" to "move", "id" to "place:alpenhaus", "to" to anchor("lift:a1"), "because" to ""))),
            "unknown id" to applied(listOf(setDense("lift:zz9", "state", "closed"))),
            "read-only river" to applied(listOf(linkedMapOf("op" to "delete", "id" to "river:trisanna", "because" to ""))),
            "add a lift" to applied(listOf(linkedMapOf("op" to "add", "tmp" to "n1", "kind" to "lift", "props" to emptyList<Any?>(), "at" to anchor("finger"), "because" to ""))),
            "11 ops" to applied((1..11).map { setDense("lift:b3", "state", "closed") }),
            "revert of a batch not in the layer" to applied(listOf(linkedMapOf("op" to "revert", "batch" to "nope", "because" to ""))),
            "bidi override in a name" to applied(listOf(setDense("lift:b3", "name", "‮B3 evil"))),
            // as a JSON escape: a raw lone surrogate cannot even be encoded as UTF-8 on the wire
            "lone surrogate in reply" to applied(listOf(setDense("lift:b3", "state", "closed")), mapOf("reply_he" to "LONE")).replace("LONE", "x\\ud800"),
            "ops is a string" to applied("x"),
            "batch is a list" to """{"kind":"applied","batch":[1,2]}""",
            "kind is a number" to """{"kind":5}""",
            "focus/reply wrong types" to """{"kind":"applied","focus":{"a":1},"reply_he":7,"batch":{"ops":[{"op":"set"}]}}""",
            "op is not an object" to applied(listOf(1, "x", null)),
            "deep nesting" to """{"kind":"noop","reply_he":"x","pad":""" + "[".repeat(1490) + "]".repeat(1490) + "}",
            "too deep" to "[".repeat(5000) + "]".repeat(5000),
            "JSON array" to "[1]",
        )
        for ((name, body) in cases) {
            next = body
            val r = try { s.say("תסגור את B3", ctx) } catch (e: Throwable) { fail("$name: say threw $e"); return }
            assertTrue("$name: $r", r !is EditResult.Applied)
            assertTrue("$name: message", r.messageHe.isNotBlank())
        }
        assertEquals(0, s.layer.batches().size)
        assertTrue(s.accept() is EditStep.NotDone)
    }

    /**
     * An answer built for another batch id, with its own res: the phone stores its own envelope, never the server's.
     * One for another site or doc rev is refused (the model chose its ids on another doc).
     */
    @Test
    fun answerForAnotherSiteIsRebuiltOnThePhone() {
        val s = session()
        next = applied(listOf(setDense("lift:b3", "state", "closed")),
            batchExtra = mapOf("batch" to "srv-evil", "res" to listOf(mapOf("id" to "lift:a1", "at_m" to listOf(99999, 0)))))
        val r = s.say("תסגור את B3", ctx) as EditResult.Applied
        val b = r.proposal.batch
        assertEquals(site, b["site"])
        assertEquals("g-1", b["batch"])
        assertEquals(1L, b["base_rev"])
        assertEquals(listOf(mapOf("id" to "lift:b3")), b["res"])

        for (extra in listOf(mapOf("site" to "ffffffffffff"), mapOf("base_rev" to 99L))) {
            next = applied(listOf(setDense("lift:b3", "state", "closed")), batchExtra = extra)
            val x = s.say("תסגור את B3", ctx)
            assertTrue("$extra: $x", x is EditResult.Invalid && x.errors.single().code == "BATCH")
        }
    }

    /** Every request body the phone builds: whole site metres and ids only, no lat/lon in any spelling. */
    @Test
    fun requestBodiesCarryNoGps() {
        next = "FLIP"
        val s = session()
        val ctxs = listOf(ctx, EditContext(), EditContext(me = Pt(-1.5, 2.5)), EditContext(focus = Pt(10.49, -10.5), spanM = 123.4, headingDeg = 359.6,
            riding = "lift:a1", visible = listOf("lift:b3", "place:alpenhaus")))
        for (c in ctxs) { s.say("תסגור את B3", c); s.accept() }
        s.undo()
        s.say("xy", ctx)
        assertTrue(bodies.size >= 5)
        val bad = Regex("(?i)\"[a-z_]*(lat|lon|lng|_ll|origin|gps|wgs)[a-z_]*\"\\s*:")
        for (b in bodies) {
            assertTrue("GPS key in $b", !bad.containsMatchIn(b))
            assertTrue("46.96 / 10.34 (site origin) in $b", !b.contains("46.96") && !b.contains("10.34"))
            val m = DocJson.parseObj(b)
            val c = m["context"] as Map<String, Any?>
            for (k in listOf("center", "finger", "me")) (c[k] as? List<*>)?.forEach { assertTrue("$k $it", it is Long) }
        }
    }

    /** One session, three threads: say+accept, undo and current at once. The file stays consistent. */
    @Test
    fun concurrentAcceptUndoCurrent() {
        next = "FLIP"
        val ids = AtomicInteger()
        val s = session(ids = { "c-${ids.incrementAndGet()}" })
        val errors = Collections.synchronizedList(ArrayList<Throwable>())
        val go = CountDownLatch(1)
        fun t(body: () -> Unit) = Thread { go.await(); try { body() } catch (e: Throwable) { errors.add(e) } }
        val ts = listOf(
            t { repeat(20) { if (s.say("תסגור את B3", ctx) is EditResult.Applied) s.accept() } },
            t { repeat(20) { s.undo(); Thread.sleep(3) } },
            t { repeat(60) { s.current(); s.pending; Thread.sleep(1) } },
        )
        ts.forEach { it.start() }
        go.countDown()
        ts.forEach { it.join(120_000) }
        assertTrue("$errors", errors.isEmpty())
        val fresh = PersonalLayer(s.layer.file, site)
        val bids = fresh.batches().map { it["batch"] }
        assertEquals(bids.size, bids.toSet().size)
        assertTrue(fresh.broken().isEmpty())
        val again = EditSession(site, ops, base, heights, fresh, EditClient(url))
        assertTrue("${again.current().report.rejected}", again.current().report.rejected.isEmpty())
        assertEquals(s.current().json, again.current().json)
        assertTrue(!File(s.layer.file.path + ".tmp").exists())
    }

    /** A crash between the tmp write and the rename: the old file wins, the next write still works, no tmp left. */
    @Test
    fun crashBeforeRenameKeepsTheOldFile() {
        next = applied(listOf(setDense("lift:b3", "state", "closed")))
        val file = File(dir, "crash.jsonl")
        val s = session(file)
        s.say("xy", ctx); s.accept()
        val good = file.readBytes()
        File(file.path + ".tmp").writeText(String(good) + "{\"v\":1,\"batch\":\"half")   // the crash left half a tmp
        val s2 = session(file, { "z-1" })
        assertEquals(1, s2.layer.batches().size)
        assertTrue(s2.current().warningsHe.isEmpty())
        s2.say("xy", ctx); assertTrue(s2.accept() is EditStep.Done)
        assertEquals(2, PersonalLayer(file, site).batches().size)
        assertTrue(!File(file.path + ".tmp").exists())
    }

    /** Unicode in say: Hebrew, RTL marks, emoji, newlines and NUL go out as valid UTF-8 JSON and the req survives. */
    @Test
    fun unicodeSay() {
        next = applied(listOf(setDense("lift:b3", "state", "closed")))
        val s = session()
        val say = "תסגור‏ את B3 🙂\nשורה\u0000 \"quoted\" \\ end"
        val r = s.say(say, ctx)
        assertTrue("$r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
        assertEquals(say.trim(), DocJson.parseObj(bodies.last())["say"])
        assertTrue(s.accept() is EditStep.Done)
        assertEquals(say.trim(), PersonalLayer(s.layer.file, site).batches().single()["req"])
    }
}
