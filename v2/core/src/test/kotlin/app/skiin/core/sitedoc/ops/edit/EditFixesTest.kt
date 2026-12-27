package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The fixes of the 2026-12-25 review beyond the finding tests of AdversarialEditTest: cancel, cleaning, filters. */
@Suppress("UNCHECKED_CAST")
class EditFixesTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)
    private lateinit var server: HttpServer
    private lateinit var dir: File
    @Volatile private var handler: (HttpExchange) -> Unit = { reply(it, "{}") }
    private val bodies = Collections.synchronizedList(ArrayList<String>())

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("fixes").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            bodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            try { handler(ex) } catch (_: Exception) { } finally { ex.close() }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private val url get() = "http://127.0.0.1:${server.address.port}"
    private val ctx = EditContext(focus = Pt(-1308.0, 1259.0))

    private fun reply(ex: HttpExchange, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        ex.sendResponseHeaders(200, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }

    private fun session() = EditSession(site, ops, base, heights, PersonalLayer(File(dir, "p.jsonl"), site), EditClient(url),
        run { var n = 0; { "f-${++n}" } })

    private fun stateAnswer(vararg sets: Pair<String, List<Pair<String, String>>>): String = DocJson.stringify(linkedMapOf<String, Any?>(
        "ok" to true, "kind" to "applied", "model" to "m", "reply_he" to "", "ask" to null, "focus" to emptyList<Any?>(),
        "batch" to linkedMapOf("ops" to sets.map { (id, kv) ->
            linkedMapOf("op" to "set", "id" to id, "props" to kv.map { linkedMapOf("k" to it.first, "v" to it.second) }, "because" to "") })))

    private fun liftOpen(s: EditSession, id: String) =
        ((s.current().effective["objects"] as Map<String, Any?>)[id] as Map<String, Any?>).let { (it["props"] as? Map<String, Any?>)?.get("state") } != "closed"

    /** Spec 12: open / closed are of a day. Yesterday's report leaves the map; a lasting change made with it stays. */
    @Test
    fun yesterdaysStateReportLeavesThePersonalMap() {
        val zone = java.time.ZoneId.of("Europe/Vienna")
        var now = java.time.ZonedDateTime.of(2026, 12, 26, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, "p.jsonl"), site), EditClient(url),
            run { var n = 0; { "f-${++n}" } }, { now }, zone)
        handler = { reply(it, stateAnswer("lift:b3" to listOf("state" to "closed"))) }
        assertTrue(s.say("B3 סגור", ctx) is EditResult.Applied)
        assertTrue(s.accept() is EditStep.Done)
        handler = { reply(it, stateAnswer("lift:a1" to listOf("state" to "closed", "name" to "Alpha"))) }
        assertTrue(s.say("A1 סגור וקוראים לו אלפא", ctx) is EditResult.Applied)
        assertTrue(s.accept() is EditStep.Done)
        assertFalse(liftOpen(s, "lift:b3"))
        assertEquals(2, s.layer.batches().size)

        now += 8 * 3_600_000L                                   // 23:00, the same day: still closed
        assertFalse(liftOpen(s, "lift:b3"))
        now += 2 * 3_600_000L                                   // 01:00 the next day
        assertTrue(liftOpen(s, "lift:b3"))
        assertEquals(1, s.layer.batches().size)                 // the mixed batch (a name) stays, closed with it
        assertFalse(liftOpen(s, "lift:a1"))
    }

    /** Spec 10, "תוקף כרטיס הבנתי כך": after 10 minutes "אשר" saves nothing. */
    @Test
    fun aProposalOlderThanTenMinutesIsNotSaved() {
        var now = 1_800_000_000_000L
        val s = EditSession(site, ops, base, heights, PersonalLayer(File(dir, "p.jsonl"), site), EditClient(url),
            run { var n = 0; { "f-${++n}" } }, { now })
        handler = { reply(it, stateAnswer("lift:b3" to listOf("state" to "closed"))) }
        assertTrue(s.say("B3 סגור", ctx) is EditResult.Applied)
        now += 10 * 60_000L + 1
        assertEquals(EditTexts.EXPIRED, (s.accept() as EditStep.NotDone).messageHe)
        assertEquals(0, s.layer.batches().size)
        assertTrue(liftOpen(s, "lift:b3"))
    }

    /** The server takes 2-300 code points after collapsing whitespace: outside that the phone says so and sends nothing. */
    @Test
    fun sayOutsideTheServersLengthIsRefusedOnThePhone() {
        handler = { reply(it, """{"kind":"noop","reply_he":"ok"}""") }
        val s = session()
        assertEquals(EditTexts.TOO_LONG, (s.say("א".repeat(301), ctx) as EditResult.Noop).messageHe)
        assertEquals(EditTexts.TOO_SHORT, (s.say(" א ", ctx) as EditResult.Noop).messageHe)
        assertTrue(bodies.isEmpty())
        // 300 letters in pairs (surrogates) and runs of spaces are still within what the server takes
        val emoji = "\uD83C\uDFBF"
        assertEquals(300, EditClean.serverLength(emoji.repeat(150) + "   \n\t " + "ב".repeat(149)))
        s.say(emoji.repeat(150) + "   \n\t " + "ב".repeat(149), ctx)                 // sent: the server's own noop comes back
        assertEquals(1, bodies.size)
        assertEquals(3, EditClean.serverLength("א\u00A0\u2003ב"))
    }

    /** Python's isspace, not Java's \\s: U+001C-1F, U+0085 and U+000B are whitespace to the server. */
    @Test
    fun serverLengthIsPythonsJoinSplit() {
        assertEquals(3, EditClean.serverLength("a\u001F\u001Fb"))
        assertEquals(3, EditClean.serverLength("\u0085a\u000B\u000Bb\u3000"))
        assertEquals(0, EditClean.serverLength(" \t\n "))
        assertEquals(5, EditClean.serverLength("ab  cd"))
    }

    /** The text box: an over-long insert in the middle is refused, the end is never silently cut. */
    @Test
    fun fitNeverDropsWhatWasWritten() {
        val full = "א".repeat(299) + "B"
        assertEquals(full, EditClean.fit(full, "x" + full))                 // insert at the start: refused
        assertEquals(full, EditClean.fit(full.dropLast(1), full + "zz"))   // typing at the end: cut to fit
        assertEquals("abc", EditClean.fit("ab", "abc"))
        assertEquals("ac", EditClean.fit("abc", "ac"))                    // deleting is always fine
    }

    @Test
    fun cancelEndsAWaitingSayAtOnce() {
        handler = { Thread.sleep(5_000); reply(it, """{"kind":"noop","reply_he":"late"}""") }
        val s = session()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val t0 = System.currentTimeMillis()
            val f = pool.submit<EditResult> { s.say("תסגור את B3", ctx) }
            Thread.sleep(300)
            s.cancel()
            val r = f.get(10, TimeUnit.SECONDS)
            assertEquals(EditResult.Cancelled, r)
            assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_000)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aNewerSaySupersedesTheRunningOne() {
        handler = { ex ->
            val b = bodies.last()
            if (b.contains("ראשון")) Thread.sleep(1_500)
            reply(ex, """{"kind":"noop","reply_he":"${if (b.contains("ראשון")) "first" else "second"}"}""")
        }
        val s = session()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<EditResult> { s.say("ראשון", ctx) }
            Thread.sleep(300)
            val second = s.say("שני", ctx)
            assertEquals(EditResult.Noop("second"), second)
            assertEquals(EditResult.Cancelled, first.get(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun serverTextsAreCleanedAndAskOptionsAreIdsOfTheDoc() {
        val evil = "שלום‮evil\u0007\nשורה " + "א".repeat(5_000)
        handler = { reply(it, DocJson.stringify(linkedMapOf("kind" to "ask", "reply_he" to evil,
            "ask" to linkedMapOf("question_he" to "איזה?⁦x⁩", "options" to listOf("lift:b3", "lift:nope", "lift:b3", 5, "lift:a1"))))) }
        val r = session().say("תסגור", ctx) as EditResult.Ask
        assertEquals(listOf("lift:b3", "lift:a1"), r.options)
        assertEquals("איזה?x", r.questionHe)
        assertFalse(r.replyHe.contains('‮'))
        assertFalse(r.replyHe.contains('\n'))
        assertTrue(r.replyHe.startsWith("שלוםevil שורה"))
        assertTrue(r.replyHe.length <= EditConst.REPLY_MAX + 1)
        assertTrue(r.replyHe.endsWith("…"))
    }

    @Test
    fun cleanHelpers() {
        assertEquals("ab�c", EditClean.say("  ab\uD800c \u0085"))
        assertEquals("a😀", EditClean.cut("a😀b", 2))
        assertEquals("😀".repeat(3), EditClean.cut("😀".repeat(5), 3))
        assertEquals("", EditClean.display(null))
        assertEquals("a b", EditClean.display("  a \n\t b  "))
    }

    @Test
    fun personalLinesLoseGeoKeysAtAnyDepth() {
        val b: JMap = linkedMapOf("v" to 1L, "batch" to "b", "site" to site, "base_rev" to 1L, "x_ll" to listOf(1, 2),
            "ops" to listOf(linkedMapOf("op" to "set", "id" to "lift:b3", "lat" to 46.9, "props" to listOf(linkedMapOf("k" to "state", "v" to "closed")),
                "at" to linkedMapOf("ref" to "me", "me_ll" to listOf(46.9, 10.3), "gps" to 1))),
            "res" to listOf(linkedMapOf("id" to "lift:b3", "lon" to 10.3), null))
        val w = EditRequest.wireBatch(b)
        val text = DocJson.stringify(w)
        assertFalse(text, Regex("(?i)lat|lon|_ll|gps").containsMatchIn(text))
        assertEquals(listOf("v", "batch", "site", "base_rev", "ops", "res"), w.keys.toList())
        assertTrue(text.contains("\"state\""))
    }

    @Test
    fun healthDoesNotWaitAMinute() {
        handler = { Thread.sleep(8_000); reply(it, """{"ok":true}""") }
        val t0 = System.currentTimeMillis()
        val h = EditClient(url).health()
        assertTrue("$h", h is Health.Down)
        assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 7_000)
    }

    @Test
    fun undoSkipsAnEditThatChangesNothing() {
        val layer = PersonalLayer(File(dir, "u.jsonl"), site)
        val c = app.skiin.core.sitedoc.ops.DocCtx(600.0, heights = heights)
        fun add(id: String, lift: String, v: String) {
            val b = linkedMapOf<String, Any?>("v" to 1L, "batch" to id, "site" to site, "base_rev" to 1L,
                "ops" to listOf(linkedMapOf("op" to "set", "id" to lift, "props" to listOf(linkedMapOf("k" to "state", "v" to v)), "because" to "")))
            val p = ops.propose(base, emptyList(), layer.batches(), b, c)
            assertTrue("${p.errors}", p.ok)
            layer.append(p.batch!!)
        }
        add("b1", "lift:a1", "closed")
        add("b2", "lift:b3", "open")                           // B3 is open already: no visible change
        val u = layer.undoLast(ops, base, c, "u1")!!
        assertTrue(u.ok)
        val op = ((u.batch!!["ops"] as List<*>)[0] as Map<String, Any?>)
        assertEquals("b2 changes nothing when reverted, b1 does", "b1", op["batch"])
    }
}
