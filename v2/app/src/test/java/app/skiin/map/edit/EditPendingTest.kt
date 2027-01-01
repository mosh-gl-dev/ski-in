package app.skiin.map.edit

import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.edit.EditClient
import app.skiin.core.sitedoc.ops.edit.EditTexts as CoreTexts
import app.skiin.core.sitedoc.ops.edit.PendingMark
import app.skiin.core.sitedoc.ops.edit.PendingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Spec 11 ("דבר אל המפה") and spec 10, rule 21: a proposal the server took for review is marked on my own map until
 * it is decided, I undo it, or 30 days pass. The model runs on the PC as in [EditMicModelTest]: the app's assets, a
 * tiny fake server, a temp folder as the phone's files.
 */
class EditPendingTest {
    private val site = "3e67d6a45d39"
    private val assets = File("src/main/assets")
    private val day = 24L * 60 * 60_000L
    private lateinit var dir: File
    private lateinit var server: MiniServer
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    @Volatile private var now = 1_000L

    private inner class Files0 : EditFiles {
        override fun asset(path: String): String? {
            val f = File(assets, path)
            return if (f.isFile) f.readText(Charsets.UTF_8) else null
        }
        override fun editedDoc(site: String) = File(File(dir, "ext/maps"), "$site.doc.json")
        override val personalDir: File get() = File(dir, "files/edits")
        override fun publishedDoc(site: String) = File(File(dir, "files/site-maps"), "$site.doc.json")
    }

    @Before
    fun setUp() {
        assumeTrue("app assets", File(assets, EditConst.ASSET_RULES).isFile && File(assets, EditConst.assetDoc(site)).isFile)
        dir = Files.createTempDirectory("editpending").toFile()
        server = MiniServer()
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) server.close()
        scope.cancel()
        main.close()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun model(): EditMicModel =
        EditMicModel(site, Files0(), EditClient(server.url, 1_000, 5_000, submitPath = "/v1/edit/submit"), scope, clock = { now })
            .apply { me = { null } }

    private fun onMain(block: () -> Unit) = runBlocking { withContext(main) { block() } }
    private fun init(m: EditMicModel): Boolean = runBlocking { withContext(main) { m.init() } }
    private fun watch(m: EditMicModel) = runBlocking { withContext(main) { m.watchOnce() } }
    private fun pending(m: EditMicModel): List<PendingMark> = runBlocking { withContext(main) { m.pending } }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val t0 = System.currentTimeMillis()
        while (!ok()) {
            if (System.currentTimeMillis() - t0 > 15_000) throw AssertionError("waiting for $what")
            Thread.sleep(20)
        }
    }

    private fun ui(m: EditMicModel): MicUi = runBlocking { withContext(main) { m.ui } }

    /** One `set` of the model's answer: [key] = [value] on the object [id]. */
    private fun set(id: String, key: String, value: String): Map<String, Any?> = linkedMapOf("op" to "set", "id" to id,
        "props" to listOf(linkedMapOf("k" to key, "v" to value)), "because" to "")

    /** The model's answer with the ops [ops]. */
    private fun answer(vararg ops: Map<String, Any?>) = DocJson.stringify(linkedMapOf("ok" to true, "kind" to "applied", "model" to "m",
        "reply_he" to "בסדר.", "ask" to null, "focus" to listOf("lift:a1"),
        "batch" to linkedMapOf("v" to 1L, "batch" to "x", "ops" to ops.toList(), "res" to emptyList<Any?>()),
        "errors" to emptyList<Any?>()))

    /** The model's answer: a lasting change (a name), so the server stores a proposal; or a state report. */
    private fun setA1(key: String, value: String) = answer(set("lift:a1", key, value))

    /**
     * A clean track that rode lift:a1 a few minutes ago, so a report about it weighs 2 and is sent (spec 10, rule
     * 18). The session weighs by the clock of the computer and the model stamps by [now]: one part for each, so the
     * test does not depend on which of the two the weight reads.
     */
    private fun rodeA1(): List<TrackPart> {
        fun part(t0: Long, t1: Long) = TrackPart(
            kind = PartKind.MEASURED, liftId = "lift:a1", runIds = arrayOf(null, null), t = longArrayOf(t0, t1),
            e = doubleArrayOf(0.0, 0.0), n = doubleArrayOf(0.0, 0.0), alt = doubleArrayOf(0.0, 0.0), lengthM = 100.0,
        )
        val real = System.currentTimeMillis()
        return listOf(part(real - 600_000, real - 300_000), part(now - 600, now - 300))
    }

    /** say -> the card -> "אשר", with [submitAnswer] as what the server says to the submit. */
    private fun propose(m: EditMicModel, answer: String, submitAnswer: Pair<Int, String>): MicUi.Saved {
        server.next = 200 to answer
        onMain { m.say("השם של הרכבל הזה אלפא") }
        waitFor("a proposal") { ui(m) is MicUi.Proposal }
        server.next = submitAnswer
        onMain { m.accept() }
        waitFor("saved") { ui(m) is MicUi.Saved }
        return ui(m) as MicUi.Saved
    }

    private val review = 200 to """{"ok": true, "proposal": "0123456789abcdef", "status": "review"}"""

    @Test
    fun aProposalTheServerTookIsMarkedUntilItIsDecided() {
        val m = model()
        assertTrue(init(m))
        assertTrue(pending(m).isEmpty())
        propose(m, setA1("name", "Alpha"), review)
        waitFor("the note of the server") { (ui(m) as? MicUi.Saved)?.noteHe == CoreTexts.PROPOSAL_SENT }
        val marks = pending(m)
        assertEquals(listOf("lift:a1"), marks.map { it.id })
        assertTrue(marks[0].lines.isNotEmpty())
        // kept on the phone only, next to the personal layer; nothing but the submit itself went out
        val file = File(dir, "files/edits/$site.sent.jsonl")
        assertTrue(file.isFile)
        assertEquals("0123456789abcdef", PendingStore(file).list().single().proposal)
        assertEquals(setOf("batch", "weight"), DocJson.parseObj(server.requests.last()).keys)

        // an app restart still shows it
        val again = model()
        assertTrue(init(again))
        assertEquals(listOf("lift:a1"), pending(again).map { it.id })

        // the decision (approved or rejected) takes the mark off at the next check of the open map
        assertTrue(PendingStore(file).decided("0123456789abcdef"))
        watch(again)
        assertTrue(pending(again).isEmpty())
    }

    @Test
    fun theMarkGoesAfterThirtyDays() {
        val m = model()
        assertTrue(init(m))
        propose(m, setA1("name", "Alpha"), review)
        waitFor("the mark") { pending(m).isNotEmpty() }
        now += 30 * day
        watch(m)
        assertEquals(1, pending(m).size)
        now += 1
        watch(m)
        assertTrue(pending(m).isEmpty())
        assertFalse("nothing is kept of a proposal that is no longer shown", File(dir, "files/edits/$site.sent.jsonl").exists())
    }

    @Test
    fun anUndoneProposalIsNotMarked() {
        val m = model()
        assertTrue(init(m))
        propose(m, setA1("name", "Alpha"), review)
        waitFor("the mark") { pending(m).isNotEmpty() }
        onMain { m.undo() }
        waitFor("the mark to go") { pending(m).isEmpty() }
    }

    /**
     * An older check of the marks that ends after a newer one (the answer of a submit against an undo) shows its old
     * marks last. They must not stay: the key that comes with them is not the real one, so the next check of the
     * open map makes the marks again.
     */
    @Test
    fun marksOfAnOvertakenCheckAreMadeAgainAtTheNextOne() {
        val m = model()
        assertTrue(init(m))
        propose(m, setA1("name", "Alpha"), review)
        waitFor("the mark") { pending(m).isNotEmpty() }
        val old = runBlocking { withContext(main) { m.pendingShown() } }
        assertEquals(listOf("lift:a1"), old.marks.map { it.id })
        onMain { m.undo() }
        waitFor("the mark to go") { pending(m).isEmpty() }
        // the proposal still waits in the file (an undo does not take it out), so the marks have a key of their own
        assertTrue(File(dir, "files/edits/$site.sent.jsonl").isFile)
        val fresh = runBlocking { withContext(main) { m.pendingShown() } }
        assertTrue("the undo changed what the marks are made of", fresh.key != null && fresh.key != old.key)
        // the overtaken check hands its result in only now
        onMain { m.showPending(old) }
        assertEquals(listOf("lift:a1"), pending(m).map { it.id })
        watch(m)
        assertTrue("the undone proposal is still marked", pending(m).isEmpty())
    }

    /** A batch of a report and a lasting change, taken for review: the change is marked, the report is not. */
    @Test
    fun ofAReportAndAChangeTogetherOnlyTheChangeIsMarked() {
        val m = model().apply { track = { rodeA1() } }
        assertTrue(init(m))
        propose(m, answer(set("lift:a1", "state", "closed"), set("lift:b3", "name", "Beta")), review)
        waitFor("the note of the server") { (ui(m) as? MicUi.Saved)?.noteHe == CoreTexts.PROPOSAL_SENT }
        assertEquals(listOf("lift:b3"), pending(m).map { it.id })
        val sent = PendingStore(File(dir, "files/edits/$site.sent.jsonl")).list().single()
        assertEquals(listOf("lift:a1"), sent.skip)
    }

    @Test
    fun aStateReportAndAProposalThatWasNotSentAreNotMarked() {
        // "סגור עכשיו" is an answer, not a proposal (spec 10, rule 21): the server stores none, nothing waits.
        // The skier rode the lift, so the report is really sent and the server really answers "noted": from far away
        // nothing would be sent at all, and this test would pass without asking the server anything.
        val m = model().apply { track = { rodeA1() } }
        assertTrue(init(m))
        server.next = 200 to setA1("state", "closed")
        onMain { m.say("הרכבל הזה סגור") }
        waitFor("a proposal") { ui(m) is MicUi.Proposal }
        val before = server.requests.size
        server.next = 200 to """{"ok": true, "proposal": null, "status": "noted"}"""
        onMain { m.accept() }
        waitFor("the answer to the report") { (ui(m) as? MicUi.Saved)?.noteHe == CoreTexts.REPORT_NOTED }
        val submit = DocJson.parseObj(server.requests.drop(before).single())
        assertEquals(2L, (submit["weight"] as Number).toLong())
        watch(m)
        assertTrue(pending(m).isEmpty())
        assertFalse("an answered report is not kept as a waiting proposal", File(dir, "files/edits/$site.sent.jsonl").exists())
        // the submit failed (the server is down): the change is on my map, but no approval is waited for
        onMain { m.dismiss() }
        propose(m, setA1("name", "Alpha"), 503 to """{"ok": false, "error": "down"}""")
        Thread.sleep(300)
        watch(m)
        assertTrue(pending(m).isEmpty())
        assertFalse(File(dir, "files/edits/$site.sent.jsonl").exists())
    }

    @Test
    fun theMarksBecomeWhatTheMapDraws() {
        assertNull(EditPending.overlay(emptyList(), "ממתין לאישור"))
        val line = PendingMark("p-1", "lift:a1", listOf(listOf(Pt(0.4, 0.6), Pt(10.5, -20.5))), null, Pt(5.0, -10.0))
        val place = PendingMark("p-1", "place:x", emptyList(), Pt(7.0, 8.0), Pt(7.0, 8.0))
        val o = EditPending.overlay(listOf(line, place), "ממתין לאישור")!!
        assertEquals("ממתין לאישור", o.tag)
        assertEquals(2, o.shapes.size)
        // whole metres, east then north, as every line of the map
        assertArrayEquals(intArrayOf(0, 1, 11, -20), o.shapes[0].lines.single())
        assertFalse(o.shapes[0].point)
        assertEquals(5.0, o.shapes[0].tagE, 0.0)
        assertEquals(-10.0, o.shapes[0].tagN, 0.0)
        assertTrue(o.shapes[1].point)
        assertTrue(o.shapes[1].lines.isEmpty())
        assertEquals(7.0, o.shapes[1].pointE, 0.0)
        assertEquals(8.0, o.shapes[1].pointN, 0.0)
    }

    /** HTTP/1.1 enough for EditClient: one request per connection, Content-Length bodies (as in EditMicModelTest). */
    private class MiniServer : AutoCloseable {
        private val sock = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${sock.localPort}"
        @Volatile var next: Pair<Int, String> = 200 to "{}"
        val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val thread = Thread {
            while (!sock.isClosed) {
                val c = try { sock.accept() } catch (_: Exception) { break }
                Thread { serve(c) }.start()
            }
        }.apply { isDaemon = true; start() }

        private fun serve(c: Socket): Unit = c.use {
            val input = c.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) return@use
                head.append(b.toChar())
            }
            val lines = head.lines()
            val n = lines.firstOrNull { it.lowercase().startsWith("content-length:") }?.substringAfter(':')?.trim()?.toInt() ?: 0
            val body = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(body, got, n - got)
                if (r < 0) break
                got += r
            }
            // a health check is no request of the flow: answered, not recorded
            val (code, text) = if (lines[0].split(" ")[1] == "/health") 200 to """{"ok": true, "dry": true, "model": "m"}""" else {
                requests.add(body.toString(Charsets.UTF_8))
                next
            }
            val out = text.toByteArray(Charsets.UTF_8)
            c.getOutputStream().apply {
                write("HTTP/1.1 $code X\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(out)
                flush()
            }
            Unit
        }

        override fun close() {
            sock.close()
            thread.interrupt()
        }
    }
}
