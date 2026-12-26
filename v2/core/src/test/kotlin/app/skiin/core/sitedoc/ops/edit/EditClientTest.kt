package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

/** EditClient + EditSession against a fake server: the phone never trusts what comes back. */
@Suppress("UNCHECKED_CAST")
class EditClientTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)
    private lateinit var server: HttpServer
    private lateinit var dir: File

    /** What the fake answers next: (status, body). */
    @Volatile private var next: Pair<Int, String> = 200 to "{}"
    @Volatile private var lastBody: String = ""

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("editclient").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            lastBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val (code, body) = if (ex.requestURI.path == "/health") 200 to """{"ok": true, "dry": true, "model": "m"}""" else next
            val b = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(code, b.size.toLong())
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

    private fun session(client: EditClient = EditClient(url)) =
        EditSession(site, ops, base, heights, PersonalLayer(File(dir, "p.jsonl"), site), client, idSeq())

    private fun idSeq(): () -> String { var n = 0; return { "t-${++n}" } }

    private fun answer(kind: String, ops: List<Any?> = emptyList(), reply: String = "", ask: JMap? = null, focus: List<String> = emptyList()): String =
        DocJson.stringify(linkedMapOf("ok" to true, "kind" to kind, "model" to "claude-haiku-5-5", "reply_he" to reply, "ask" to ask,
            "focus" to focus, "batch" to if (kind == "applied") linkedMapOf("v" to 1L, "batch" to "t-1", "ops" to ops,
                "res" to listOf(linkedMapOf("id" to "lift:a1"))) else null, "errors" to emptyList<Any?>()))

    private fun setDense(id: String, k: String, v: String): JMap = linkedMapOf("op" to "set", "id" to id,
        "props" to listOf(linkedMapOf("k" to k, "v" to v)), "because" to "")

    private val ctx = EditContext(focus = Pt(-1308.0, 1259.0))

    @Test
    fun appliedIsRevalidatedWithThePhonesOwnResolution() {
        val s = session()
        next = 200 to answer("applied", listOf(setDense("lift:B3", "state", "closed")), "B3 נסגר.", focus = listOf("lift:b3"))
        val r = s.say("הרכבל הזה סגור", ctx)
        assertTrue("$r", r is EditResult.Applied)
        val p = (r as EditResult.Applied).proposal
        // the server's res said lift:a1; the phone resolves the ops itself
        assertEquals("lift:b3", ((p.batch["res"] as List<*>)[0] as Map<*, *>)["id"])
        assertEquals(listOf("lift:b3"), p.diff["PROPS_REBUILD"])
        assertEquals(listOf("B3 Idjochbahn ייסגר"), p.summaryHe)
        assertEquals("B3 נסגר.", r.messageHe)
        assertEquals("ai:claude-haiku-5-5", p.batch["via"])

        // what went out: site metres and ids, the batch id, the personal layer
        val sent = DocJson.parseObj(lastBody)
        assertEquals(listOf("site", "base_rev", "context", "say", "batch", "personal"), sent.keys.toList())
        assertEquals("t-1", sent["batch"])
        assertEquals(listOf(-1308L, 1259L), (sent["context"] as Map<*, *>)["finger"])

        val done = s.accept()
        assertTrue(done is EditStep.Done)
        val doc = app.skiin.core.sitedoc.SiteDocParser.parse((done as EditStep.Done).doc.json)
        assertTrue(!doc.lifts.first { it.id == "lift:b3" }.open)
        assertEquals(1, s.layer.batches().size)

        // the next request carries the layer
        next = 200 to answer("noop", reply = "אין מה לשנות.")
        assertEquals(EditResult.Noop("אין מה לשנות."), s.say("כלום", ctx))
        assertEquals(1, (DocJson.parseObj(lastBody)["personal"] as List<*>).size)
    }

    @Test
    fun invalidAnswersAreRefusedWithCodes() {
        val s = session()
        next = 200 to answer("applied", listOf(setDense("lift:b3", "colour", "כחול")))
        val r1 = s.say("כחול", ctx)
        assertTrue("$r1", r1 is EditResult.Invalid)
        assertEquals("PROP", (r1 as EditResult.Invalid).errors.first().code)
        assertNull(s.pending)

        next = 200 to answer("applied", listOf(linkedMapOf("op" to "delete", "id" to "river:trisanna", "because" to "")))
        val r2 = s.say("תמחק את הנהר", ctx)
        assertEquals("KIND_OP", (r2 as EditResult.Invalid).errors.first().code)          // rivers are read-only

        next = 200 to answer("applied", listOf(linkedMapOf("op" to "set", "id" to "lift:b3")))          // not the dense schema
        assertEquals("SCHEMA", (s.say("xy", ctx) as EditResult.Invalid).errors.first().code)

        next = 200 to answer("weird")
        assertTrue(s.say("xy", ctx) is EditResult.Invalid)
        assertEquals(0, s.layer.batches().size)
        assertTrue(s.accept() is EditStep.NotDone)
    }

    @Test
    fun askNoopRefusedAndHttpErrors() {
        val s = session()
        next = 200 to answer("ask", ask = linkedMapOf("question_he" to "איזה רכבל?", "options" to listOf("lift:b3", "lift:a1")))
        assertEquals(EditResult.Ask("איזה רכבל?", listOf("lift:b3", "lift:a1")), s.say("הרכבל הזה", ctx))
        next = 200 to answer("refused")
        assertEquals(EditTexts.REFUSED, s.say("xy", ctx).messageHe)
        next = 409 to """{"ok": false, "error": "base_rev 2, doc rev 1"}"""
        val r = s.say("xy", ctx)
        assertEquals(409, (r as EditResult.HttpError).code)
        assertEquals(EditTexts.REV_MISMATCH, r.messageHe)
        next = 200 to "not json"
        assertEquals(EditResult.HttpError(200, "not json"), s.say("xy", ctx))
        assertEquals(EditResult.Noop(EditTexts.EMPTY_SAY), s.say("   ", ctx))
        assertEquals(Health.Up(true, "m"), EditClient(url).health())
    }

    @Test
    fun unreachableOnAClosedPort() {
        val port = Py.freePort()
        val c = EditClient("http://127.0.0.1:$port")
        val h = c.health()
        assertTrue("$h", h is Health.Down && (h.result as EditResult.Unreachable).why == Unreach.NO_SERVER)
        val r = session(c).say("תסגור את B3", ctx)
        assertEquals(Unreach.NO_SERVER, (r as EditResult.Unreachable).why)
        assertEquals(EditTexts.NO_SERVER, r.messageHe)
    }

    @Test
    fun acceptAfterTheLayerMovedIsProposedAgain() {
        val s = session()
        next = 200 to answer("applied", listOf(setDense("lift:b3", "state", "closed")))
        assertTrue(s.say("xy", ctx) is EditResult.Applied)
        assertTrue(s.accept() is EditStep.Done)
        next = 200 to answer("applied", listOf(setDense("lift:a1", "state", "closed")))
        assertTrue(s.say("yz", ctx) is EditResult.Applied)
        // the file changes under the pending proposal (a push from the PC): accept validates again
        s.layer.file.writeText("")
        val done = s.accept()
        assertTrue("$done", done is EditStep.Done)
        assertEquals(listOf("t-2"), s.layer.batches().map { it["batch"] })
        assertEquals(listOf("A1 Silvrettabahn ייסגר"), (done as EditStep.Done).summaryHe)
    }
}
