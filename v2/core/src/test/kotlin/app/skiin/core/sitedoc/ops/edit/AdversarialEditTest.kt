package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.URL
import java.net.URLStreamHandler
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Adversarial review of core/sitedoc/ops/edit (2026-12-25). Every test here is a FINDING: it fails on the code as
 * reviewed and passes once the finding is fixed. The guards that already hold are in AdversarialGuardsTest.
 */
@Suppress("UNCHECKED_CAST")
class AdversarialEditTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)
    private lateinit var server: HttpServer
    private lateinit var dir: File

    /** The fake's handler for /edit. */
    @Volatile private var handler: (HttpExchange) -> Unit = { reply(it, 200, "{}") }
    private val bodies = Collections.synchronizedList(ArrayList<String>())

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("adversarial").toFile()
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

    private fun reply(ex: HttpExchange, code: Int, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }

    private fun idSeq(): () -> String { var n = 0; return { "t-${++n}" } }

    private fun session(client: EditClient = EditClient(url), b: JMap = base, file: File = File(dir, "p.jsonl")) =
        EditSession(site, ops, b, heights, PersonalLayer(file, site), client, idSeq())

    private fun answer(kind: String, ops: List<Any?> = emptyList(), reply: String = "", focus: List<String> = emptyList()): String =
        DocJson.stringify(linkedMapOf("ok" to true, "kind" to kind, "model" to "m", "reply_he" to reply, "ask" to null,
            "focus" to focus, "batch" to if (kind == "applied") linkedMapOf("v" to 1L, "batch" to "t-1", "ops" to ops) else null))

    private fun setDense(id: String, k: String, v: String): JMap = linkedMapOf("op" to "set", "id" to id,
        "props" to listOf(linkedMapOf("k" to k, "v" to v)), "because" to "")

    private fun anchor(ref: String): JMap = linkedMapOf("ref" to ref, "where" to "point", "t" to 0.5, "side" to "none", "to" to "",
        "offset" to linkedMapOf("dir" to "none", "amount" to "none", "m" to 0L))

    private val ctx = EditContext(focus = Pt(-1308.0, 1259.0))

    // ------------------------------------------------------------------ F1: a NaN / infinite context throws out of say()

    /**
     * FINDING F1. EditContext.requestJson() and docCtx() round with DocOps.rnd, which throws OpError("PROP") on NaN or
     * infinity. say() does not catch it, so a GPS fix or camera value that is NaN (no fix yet, a 0/0 span at an
     * extreme zoom, a compass that reports NaN) throws an exception out of EditSession.say instead of returning an
     * EditResult with a Hebrew message. Nothing is sent, but the caller's coroutine dies.
     */
    @Test
    fun f1_nonFiniteContextGivesAResultNotAnException() {
        handler = { reply(it, 200, answer("noop", reply = "x")) }
        val s = session()
        for (c in listOf(EditContext(focus = Pt(Double.NaN, 0.0)), EditContext(focus = Pt(0.0, 0.0), me = Pt(Double.POSITIVE_INFINITY, 0.0)),
            EditContext(focus = Pt(0.0, 0.0), spanM = Double.NaN), EditContext(headingDeg = Double.NaN))) {
            val r = try { s.say("תסגור את B3", c) } catch (e: Exception) {
                fail("say() threw ${e.javaClass.simpleName}: ${e.message} for $c"); return
            }
            assertTrue("$r", r.messageHe.isNotBlank())
        }
    }

    // ------------------------------------------------------------------ F2: a trickling server is never cut off

    /**
     * FINDING F2. The read timeout of HttpURLConnection is per read(), not for the whole answer. A server (or a
     * half-dead adb reverse tunnel, or a proxy) that sends one byte every 200 ms keeps say() blocked for as long as
     * it likes: here readTimeout = 500 ms and the call takes ~6 s; with READ_TIMEOUT_MS = 60 s it is unbounded.
     * EditSession has no cancel(), and the screen's model waits for the blocking call before it frees its Mutex
     * (EditMic report), so the mic stays busy. Fix: a total deadline (a watchdog that calls conn.disconnect()), and a
     * cancel hook on EditSession.
     */
    @Test
    fun f2_tricklingAnswerIsCutOffByTheDeadline() {
        handler = { ex ->
            ex.sendResponseHeaders(200, 0)                     // chunked
            val o = ex.responseBody
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 6_000) { o.write(' '.code); o.flush(); Thread.sleep(200) }
            o.write("""{"kind":"noop","reply_he":"late"}""".toByteArray()); o.close()
        }
        val client = EditClient(url, connectTimeoutMs = 1_000, readTimeoutMs = 500)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val t0 = System.currentTimeMillis()
            val r = pool.submit<EditResult> { session(client).say("תסגור את B3", ctx) }.get(30, TimeUnit.SECONDS)
            val ms = System.currentTimeMillis() - t0
            assertTrue("readTimeout 500 ms but say() took $ms ms and returned $r", ms < 3_000)
            assertEquals(Unreach.TIMEOUT, (r as EditResult.Unreachable).why)
        } finally {
            pool.shutdownNow()
        }
    }

    // ------------------------------------------------------------------ F3: no cap on the answer size

    /**
     * FINDING F3. EditClient.read() reads the whole body into memory with no limit (readBytes, then a String, then a
     * kotlinx tree, then a plain tree: ~5 copies). A 24 MB answer is accepted and its 24 M-char reply_he is handed to
     * the UI; a few times that is an OutOfMemoryError on the phone, a java.lang.Error that no catch in call() / say()
     * handles. reply_he / question_he of ask, noop and refused are not checked at all (length, controls, bidi).
     */
    @Test
    fun f3_hugeAnswerIsRefused() {
        val big = "א".repeat(12 * 1024 * 1024)                 // 24 MB of UTF-8
        handler = { reply(it, 200, """{"kind":"noop","reply_he":"$big"}""") }
        val r = session().say("תסגור את B3", ctx)
        assertTrue("a ${big.length}-char reply_he was accepted: ${r.javaClass.simpleName}", r !is EditResult.Noop || r.replyHe.length < 10_000)
    }

    // ------------------------------------------------------------------ F4: EPERM (Android 13+ without INTERNET) -> NO_SERVER

    /**
     * FINDING F4. Without the INTERNET permission, newer Android kernels deny socket() through the eBPF cgroup hook,
     * which gives "socket failed: EPERM (Operation not permitted)" (EACCES / "Permission denied" was the old
     * paranoid-network kernel path). EditClient only looks for EACCES / "Permission denied", so on a Galaxy A16
     * (Android 14+) the missing permission is reported as NO_SERVER ("start the server / adb reverse"), which sends
     * the user to the wrong fix.
     */
    @Test
    fun f4_epermIsNoPermission() {
        FakeProto.install()
        FakeProto.message = "socket failed: EACCES (Permission denied)"
        assertEquals(Unreach.NO_PERMISSION, ((EditClient("fakeperm://x").send(req()) as EditClient.Raw.Failed).result as EditResult.Unreachable).why)
        FakeProto.message = "socket failed: EPERM (Operation not permitted)"
        val r = (EditClient("fakeperm://x").send(req()) as EditClient.Raw.Failed).result as EditResult.Unreachable
        assertEquals("EPERM: ${r.detail}", Unreach.NO_PERMISSION, r.why)
    }

    private fun req() = EditRequest(site, 1, "x", ctx, "t-1")

    /** A URL protocol whose connection fails as Android's socket() does. Installed once per JVM, other protocols untouched. */
    object FakeProto {
        @Volatile var message = ""
        private var installed = false

        @Synchronized
        fun install() {
            if (installed) return
            try {
                URL.setURLStreamHandlerFactory { proto ->
                    if (proto != "fakeperm") null else object : URLStreamHandler() {
                        override fun openConnection(u: URL) = object : HttpURLConnection(u) {
                            override fun connect() { throw SocketException(message) }
                            override fun disconnect() {}
                            override fun usingProxy() = false
                        }
                    }
                }
            } catch (_: Error) { }
            installed = true
        }
    }

    // ------------------------------------------------------------------ F5: the say cut splits a surrogate pair

    /**
     * FINDING F5. validate() stores req = say.take(500): UTF-16 units, so an emoji (or any non-BMP char) at position
     * 499 is cut in half. The lone surrogate then fails batch_schema's text check and a valid answer becomes
     * Invalid(SCHEMA "text with a lone surrogate") with the misleading "the change did not pass the check" text.
     * (The harness cuts say[:500] by code points, so the two sides also disagree on req.)
     */
    @Test
    fun f5_emojiAtTheReqCutStillApplies() {
        handler = { reply(it, 200, answer("applied", listOf(setDense("lift:b3", "state", "closed")))) }
        // now: the server takes up to 300 code points, so the emoji sits on the last one (UTF-16 units 300-301)
        val say = "תסגור את B3 " + "א".repeat(287) + "😀"
        assertEquals(EditConst.REQ_MAX, EditClean.serverLength(say))
        val r = session().say(say, ctx)
        assertTrue("$r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
    }

    /**
     * FINDING F5b. A lone surrogate in the typed / recognised text (a broken IME, a cut paste) is sent as '?' (UTF-8
     * encoder), but req keeps it, so every answer, however valid, is Invalid(SCHEMA). say() should sanitise the text
     * once (replace lone surrogates and controls) before it is sent and stored.
     */
    @Test
    fun f5b_loneSurrogateInSayStillApplies() {
        handler = { reply(it, 200, answer("applied", listOf(setDense("lift:b3", "state", "closed")))) }
        val r = session().say("תסגור את B3 \uD83D", ctx)
        assertTrue("$r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
    }

    // ------------------------------------------------------------------ F6/F7: stale base doc under existing personal batches

    /** Personal layer made on rev 1: b1 closes A1; b2 closes B3 and nudges Alpenhaus 40 m west. Base rev 2 reclassifies Alpenhaus. */
    private fun staleSetup(): Pair<EditSession, JMap> {
        val file = File(dir, "stale.jsonl")
        val layer = PersonalLayer(file, site)
        val c = DocCtx(600.0, heights = heights)
        fun add(id: String, vararg o: JMap) {
            val b = linkedMapOf<String, Any?>("v" to 1L, "batch" to id, "site" to site, "base_rev" to 1L, "ops" to o.toList())
            val p = ops.propose(base, emptyList(), layer.batches(), b, c)
            assertTrue("${p.errors}", p.ok)
            layer.append(p.batch!!)
        }
        add("b1", setDense("lift:a1", "state", "closed"))
        add("b2", setDense("lift:b3", "state", "closed"),
            linkedMapOf("op" to "nudge", "id" to "place:alpenhaus", "dir" to "west", "amount" to "m", "m" to 40L, "because" to ""))
        val base2 = DocJson.deepCopy(base)
        base2["rev"] = 2L
        // the re-extracted map (rev 2) has Alpenhaus as a building: nudge is no longer an op of its kind (KIND_OP)
        (DocOps.objects(base2)["place:alpenhaus"] as JMap)["kind"] = "building"
        return session(b = base2, file = file) to base2
    }

    private fun state(eff: Map<String, Any?>, id: String) = ((DocOps.objects(eff)[id] as Map<String, Any?>)["props"] as Map<String, Any?>)["state"]

    /**
     * FINDING F6. A stored batch that fails on replay with a code outside replay_orphan_codes (KIND_OP, PROP, RANGE,
     * OUTSIDE_SITE, BATCH...) is rejected WHOLE by DocOps.fold, and FoldedDoc.warningsHe reports only broken lines
     * and orphans, not report.rejected. Here a new base rev turns Alpenhaus into a building: the user's "B3 closed"
     * in the same batch silently disappears, with no warning at all.
     */
    @Test
    fun f6_rejectedBatchesAreReported() {
        val (s, _) = staleSetup()
        val cur = s.current()
        assertEquals(listOf("b2"), cur.report.rejected.map { it.batch })   // the engine knows
        assertEquals("open", state(cur.effective, "lift:b3"))              // the B3 edit is gone
        assertTrue("b2 was dropped on fold but warningsHe is ${cur.warningsHe}", cur.warningsHe.isNotEmpty())
    }

    /**
     * FINDING F7. undo() reverts the latest non-reverted batch of the FILE (revert_target 'prev'), even when that
     * batch had no effect on the folded doc (rejected on replay, as in F6, or a no-op set). The user taps "undo",
     * gets "בוטל השינוי האחרון" with an empty summary, and the map does not change: A1, the edit they can see, stays
     * closed until a second tap. undo should skip batches the fold rejected (report.applied), or say so.
     */
    @Test
    fun f7_undoUndoesSomethingVisible() {
        val (s, _) = staleSetup()
        val before = s.current().json
        val u = s.undo()
        assertTrue("$u", u is EditStep.Done)
        u as EditStep.Done
        assertNotEquals("undo said '${u.messageHe}' (summary ${u.summaryHe}) but the doc did not change", before, u.doc.json)
    }

    // ------------------------------------------------------------------ F8: focus_point after undo differs from the harness

    /**
     * FINDING F8. undo() clears lastFocus, so the phone validates the next answer with focus_point = none. The
     * harness never hears of the undo: its turns still end with the applied turn and context.build gives
     * focus_point = the object of that turn (checked below with the real context.py when Python is there). The model
     * sees "focus_point: [e, n]" and answers with ref "focus_point"; the harness validates it, the phone refuses it
     * (UNKNOWN_ID "the context has no focus_point"). The same happens after an app restart (a new EditSession starts
     * with no lastFocus while the harness keeps its turns). Fix: keep lastFocus across undo (the harness rule is "the
     * focus of the last turn"), or send the phone's focus_point / turns in the request so both sides use one value.
     */
    @Test
    fun f8_focusPointAfterUndoMatchesTheHarness() {
        val s = session()
        handler = { reply(it, 200, answer("applied", listOf(setDense("lift:b3", "state", "closed")), focus = listOf("lift:b3"))) }
        assertTrue(s.say("תסגור את B3", ctx) is EditResult.Applied)
        assertTrue(s.accept() is EditStep.Done)
        assertTrue(s.undo() is EditStep.Done)

        // what the harness computes for the next turn: the doc after the undo, turns = [the applied B3 turn]
        Py.exe?.let {
            val code = "import sys, json; sys.path.insert(0, 'tools/ai'); import context, ops; " +
                "d = ops.load_doc('$site'); " +
                "t, c = context.build('$site', d, {'span_m': 600, 'center': [-1308, 1259], 'finger': [-1308, 1259]}, " +
                "[{'say': 'x', 'outcome': 'applied', 'focus': ['lift:b3']}]); print(json.dumps(c['focus_point']))"
            val (rc, out, err) = Py.run("-c", code)
            assertEquals(err, 0, rc)
            assertTrue("the harness has a focus_point after the undo: $out", out.trim() != "null")
        }

        // and the phone now tells the harness its own focus point, which context.build takes over its turns
        val sentFp = (DocJson.parseObj(bodies.last())["context"] as Map<String, Any?>).let { it.containsKey("focus_point") to it["focus_point"] }
        Py.exe?.let {
            val code = "import sys, json; sys.path.insert(0, 'tools/ai'); import context, ops; " +
                "d = ops.load_doc('$site'); turns = [{'say': 'x', 'outcome': 'applied', 'focus': ['lift:b3']}]; " +
                "a = context.build('$site', d, {'span_m': 600, 'focus_point': None}, turns)[1]['focus_point']; " +
                "b = context.build('$site', d, {'span_m': 600, 'focus_point': [10.4, -3.5]}, turns)[1]['focus_point']; " +
                "print(json.dumps([a, b]))"
            val (rc, out, err) = Py.run("-c", code)
            assertEquals(err, 0, rc)
            assertEquals("[null, [10, -3]]", out.trim())
        }

        val add = linkedMapOf<String, Any?>("op" to "add", "tmp" to "n1", "kind" to "place",
            "props" to listOf(linkedMapOf("k" to "place_kind", "v" to "food")), "at" to anchor("focus_point"), "because" to "")
        handler = { reply(it, 200, answer("applied", listOf(add), focus = listOf("n1"))) }
        val r = s.say("יש פה מסעדה", ctx)
        assertTrue("the harness accepted this answer; the phone says $r ${(r as? EditResult.Invalid)?.errors}", r is EditResult.Applied)
        // the request that got this answer carried the phone's focus point (B3's point, kept across the undo)
        val fp = (DocJson.parseObj(bodies.last())["context"] as Map<String, Any?>)["focus_point"] as List<*>
        assertEquals(2, fp.size)
        assertTrue(sentFp.first)
    }

    // ------------------------------------------------------------------ F9: personal lines go to the cloud verbatim

    /**
     * FINDING F9. EditRequest.json() sends every usable line of the personal file as it is. PersonalLayer accepts any
     * JSON object with a batch id and an ops list, and the file can be pushed from the PC (adb push is a supported
     * path). Nothing filters the keys against batch_schema (which has additionalProperties: false), so a line that
     * carries a GPS field leaks it to the server on every request. The request should send only batch_schema keys.
     */
    @Test
    fun f9_personalLinesAreFilteredBeforeTheyLeave() {
        val file = File(dir, "pushed.jsonl")
        file.writeText(
            """{"v":1,"batch":"b-old","site":"$site","base_rev":1,"ops":[{"op":"set","id":"lift:b3","props":[{"k":"state","v":"closed"}],"because":""}],""" +
                """"res":[{"id":"lift:b3"}],"me_ll":[46.97123,10.34567],"gps":{"lat":46.97123,"lon":10.34567}}""" + "\n",
        )
        handler = { reply(it, 200, answer("noop", reply = "x")) }
        val s = session(file = file)
        assertEquals(1, s.layer.batches().size)
        s.say("כלום", ctx)
        val body = bodies.last()
        assertTrue("raw GPS left the phone: $body", !body.contains("46.97123") && !body.contains("\"lat\"") && !body.contains("_ll"))
    }

    // ------------------------------------------------------------------ F10: two layers on one file lose writes

    /**
     * FINDING F10. PersonalLayer is synchronized per INSTANCE. Two instances on the same file (the screen rebuilds
     * the EditSession when the base doc changes, and the old one can still be finishing an accept/undo; two
     * sessions of the same site) read-modify-write the file without a file lock and through the same "<name>.tmp":
     * appends are lost or fail with NoSuchFileException. Fix: one PersonalLayer per file (a registry keyed by the
     * canonical path) or a FileChannel lock around reload + write, and a unique tmp name.
     */
    @Test
    fun f10_twoInstancesOnOneFileKeepEveryAppend() {
        val file = File(dir, "shared.jsonl")
        val a = PersonalLayer(file, site)
        val b = PersonalLayer(file, site)
        val errors = Collections.synchronizedList(ArrayList<String>())
        fun job(l: PersonalLayer, tag: String) = Thread {
            for (i in 1..40) try {
                l.append(linkedMapOf("v" to 1L, "batch" to "$tag-$i", "site" to site, "base_rev" to 1L, "ops" to emptyList<Any?>()))
            } catch (e: Exception) { errors.add("$tag-$i ${e.javaClass.simpleName}") }
        }
        val ts = listOf(job(a, "a"), job(b, "b"))
        ts.forEach { it.start() }
        ts.forEach { it.join(60_000) }
        val n = PersonalLayer(file, site).batches().size
        assertEquals("kept $n of 80 appends; ${errors.size} threw (${errors.take(3)})", 80, n)
    }
}
