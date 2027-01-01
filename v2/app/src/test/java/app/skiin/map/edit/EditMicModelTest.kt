package app.skiin.map.edit

import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.edit.EditClient
import app.skiin.core.sitedoc.ops.edit.EditTexts as CoreTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * The microphone's model on the PC: the app's own assets (rules, schemas, the Ischgl doc), a tiny fake edit server
 * (java.net only: com.sun.net.httpserver is not on an Android unit test's compile class path), a temp folder as the
 * phone's files.
 */
@Suppress("UNCHECKED_CAST")
class EditMicModelTest {
    private val site = "3e67d6a45d39"
    private val assets = File("src/main/assets")
    private lateinit var dir: File
    private lateinit var server: MiniServer
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val docs: MutableList<String> = Collections.synchronizedList(ArrayList())

    private inner class Files0(private val noRules: Boolean = false) : EditFiles {
        override fun asset(path: String): String? {
            if (noRules && path == EditConst.ASSET_RULES) return null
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
        dir = Files.createTempDirectory("editmic").toFile()
        server = MiniServer()
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) server.close()
        scope.cancel()
        main.close()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun model(files: EditFiles = Files0(), url: String = server.url): EditMicModel =
        EditMicModel(site, files, EditClient(url, 1_000, 5_000), scope, clock = { 0L }).apply {
            focus = { Pt(-1308.4, 1259.6) }
            me = { Pt(-1200.0, 1100.0) }
            onDoc = { docs.add(it) }
        }

    private fun onMain(block: () -> Unit) = runBlocking { withContext(main) { block() } }
    private fun init(m: EditMicModel): Boolean = runBlocking { withContext(main) { m.init() } }
    private fun watch(m: EditMicModel) = runBlocking { withContext(main) { m.watchOnce() } }

    /** Waits until [ok] holds for the model's ui (the work runs on the fake main thread and on IO). */
    private fun waitUi(m: EditMicModel, what: String, ok: (MicUi) -> Boolean): MicUi {
        val t0 = System.currentTimeMillis()
        while (true) {
            val u = runBlocking { withContext(main) { m.ui } }
            if (ok(u)) return u
            if (System.currentTimeMillis() - t0 > 15_000) throw AssertionError("waiting for $what, ui = $u")
            Thread.sleep(20)
        }
    }

    private fun answer(kind: String, ops: List<Any?> = emptyList(), reply: String = "", ask: JMap? = null, focus: List<String> = emptyList()) =
        DocJson.stringify(linkedMapOf("ok" to true, "kind" to kind, "model" to "claude-haiku-5-5", "reply_he" to reply, "ask" to ask,
            "focus" to focus, "batch" to if (kind == "applied") linkedMapOf("v" to 1L, "batch" to "x", "ops" to ops, "res" to emptyList<Any?>()) else null,
            "errors" to emptyList<Any?>()))

    private fun closeB3() = answer("applied", listOf(linkedMapOf("op" to "set", "id" to "lift:B3",
        "props" to listOf(linkedMapOf("k" to "state", "v" to "closed")), "because" to "")), "B3 נסגר.", focus = listOf("lift:b3"))

    private fun b3Open(json: String) = SiteDocParser.parse(json).lifts.first { it.id == "lift:b3" }.open

    private val tinyPhoto = app.skiin.core.sitedoc.ops.edit.EditPhoto("image/jpeg", "QUJD")

    @Test
    fun aPhotoWithoutWordsGoesAsThePhotoAndIsQuotedAsAPhoto() {
        val m = model()
        assertTrue(init(m))
        onMain { m.photo { PreparedPhoto(tinyPhoto, null) } }
        waitUi(m, "the photo card") { it is MicUi.Photo }
        assertTrue(m.backCloses)
        server.next = 200 to closeB3()
        onMain { m.sendPhoto("  ") }
        val p = waitUi(m, "a proposal") { it is MicUi.Proposal } as MicUi.Proposal
        assertEquals(EditTexts.PHOTO_SAY_SHOWN, p.say)
        val sent = DocJson.parseObj(server.requests.last())
        assertEquals(app.skiin.core.sitedoc.ops.edit.EditConst.PHOTO_SAY, sent["say"])
        assertEquals(mapOf("media_type" to "image/jpeg", "data" to "QUJD"), sent["photo"])
        assertEquals(null, runBlocking { withContext(main) { m.photoThumb } })
        onMain { m.accept() }
        waitUi(m, "saved") { it is MicUi.Saved }
        assertFalse(b3Open(docs.last()))
    }

    @Test
    fun aPhotoWithWordsAndARetrySendsThePhotoAgain() {
        val m = model()
        assertTrue(init(m))
        onMain { m.photo { PreparedPhoto(tinyPhoto, null) } }
        waitUi(m, "the photo card") { it is MicUi.Photo }
        server.next = 503 to DocJson.stringify(linkedMapOf("ok" to false, "error" to "edit_off", "he" to "לא זמין"))
        onMain { m.sendPhoto("הרכבל הזה סגור") }
        val msg = waitUi(m, "the failure") { it is MicUi.Message } as MicUi.Message
        assertTrue(msg.retry)
        server.next = 200 to closeB3()
        onMain { m.retry() }
        val p = waitUi(m, "a proposal") { it is MicUi.Proposal } as MicUi.Proposal
        assertEquals("${EditTexts.PHOTO_SAY_SHOWN}: הרכבל הזה סגור", p.say)
        val sent = DocJson.parseObj(server.requests.last())
        assertEquals("הרכבל הזה סגור", sent["say"])
        assertNotNull(sent["photo"])
        // the next request in words carries no photo
        server.next = 200 to closeB3()
        onMain { m.reject(); m.say("הרכבל הזה סגור") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        assertFalse(DocJson.parseObj(server.requests.last()).containsKey("photo"))
    }

    @Test
    fun anUnreadablePhotoSaysSoAndACancelledOneShowsNothing() {
        val m = model()
        assertTrue(init(m))
        onMain { m.photo { null } }
        assertEquals(EditTexts.PHOTO_BAD, (waitUi(m, "the message") { it is MicUi.Message } as MicUi.Message).textHe)
        val gate = java.util.concurrent.CountDownLatch(1)
        onMain { m.photo { gate.await(); PreparedPhoto(tinyPhoto, null) } }
        waitUi(m, "reading") { it is MicUi.Thinking }
        onMain { m.cancel() }
        gate.countDown()
        Thread.sleep(200)
        assertEquals(MicUi.Idle, runBlocking { withContext(main) { m.ui } })
        onMain { m.photo { PreparedPhoto(tinyPhoto, null) } }
        waitUi(m, "the photo card") { it is MicUi.Photo }
        onMain { m.dismiss() }
        assertEquals(MicUi.Idle, runBlocking { withContext(main) { m.ui } })
        onMain { m.sendPhoto("x") }                             // dropped with the card: nothing is sent
        assertEquals(0, server.requests.size)
    }

    @Test
    fun withoutRulesTheMicIsOffWithTheReason() {
        val m = model(Files0(noRules = true))
        assertFalse(init(m))
        assertEquals(MicUi.Off(EditTexts.NO_RULES), m.ui)
        onMain { m.say("משהו") }                              // nothing is sent, the reason is shown
        assertEquals(EditTexts.NO_RULES, (m.ui as MicUi.Message).hintHe)
        onMain { m.dismiss() }
        assertEquals(MicUi.Off(EditTexts.NO_RULES), m.ui)
        assertEquals(0, server.requests.size)
        assertTrue(docs.isEmpty())
    }

    @Test
    fun sayAcceptUndoAndTheDocSurvivesARestart() {
        val m = model()
        assertTrue(init(m))
        assertEquals(MicUi.Idle, m.ui)
        assertTrue("no personal edits: the map's own doc stays", docs.isEmpty())

        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        val p = waitUi(m, "a proposal") { it is MicUi.Proposal } as MicUi.Proposal
        assertEquals("B3 נסגר.", p.replyHe)
        assertEquals(listOf("B3 Idjochbahn ייסגר"), p.summaryHe)
        // only site metres and ids went out
        val sent = DocJson.parseObj(server.requests.last())
        val ctx = sent["context"] as Map<String, Any?>
        assertEquals(listOf(-1308L, 1260L), ctx["finger"])
        assertEquals(listOf(-1200L, 1100L), ctx["me"])
        assertFalse(server.requests.last().contains("lat"))

        onMain { m.accept() }
        val saved = waitUi(m, "saved") { it is MicUi.Saved } as MicUi.Saved
        assertEquals(CoreTexts.ACCEPTED, saved.messageHe)
        assertTrue(m.undoOpen)
        assertEquals(1, docs.size)
        assertFalse(b3Open(docs.last()))
        val file = File(dir, "files/edits/$site.ops.jsonl")
        assertTrue(file.isFile)

        onMain { m.undo() }
        val undone = waitUi(m, "undone") { it is MicUi.Message } as MicUi.Message
        assertEquals(CoreTexts.UNDONE, undone.textHe)
        assertFalse(m.undoOpen)
        assertEquals(2, docs.size)
        assertTrue(b3Open(docs.last()))

        // close it again and keep it: a new model (an app restart) hands the folded doc over once at start
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        onMain { m.accept() }
        waitUi(m, "saved") { it is MicUi.Saved }
        docs.clear()
        val again = model()
        assertTrue(init(again))
        assertEquals(1, docs.size)
        assertFalse(b3Open(docs.last()))
        watch(again)
        assertEquals("nothing changed: not handed over again", 1, docs.size)

        // a pushed personal file (same time, new content) is seen by content
        val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        file.writeText(lines.first() + "\n", Charsets.UTF_8)
        watch(again)
        assertEquals(2, docs.size)
        assertFalse(b3Open(docs.last()))
    }

    @Test
    fun aChangedBaseFileIsFoldedAgain() {
        val m = model()
        assertTrue(init(m))
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        onMain { m.accept() }
        waitUi(m, "saved") { it is MicUi.Saved }
        assertEquals(1, docs.size)

        // the PC pushes an edited map: same doc with other spacing, so another hash
        val f = Files0().editedDoc(site)
        f.parentFile!!.mkdirs()
        f.writeText(File(assets, EditConst.assetDoc(site)).readText(Charsets.UTF_8) + "\n", Charsets.UTF_8)
        watch(m)
        assertEquals(2, docs.size)
        assertFalse("the personal edit is folded over the new base", b3Open(docs.last()))

        // a broken pushed file: the last good base stays (as MapStore keeps the last good doc), nothing new is drawn
        f.writeText("{ not json", Charsets.UTF_8)
        watch(m)
        assertEquals(2, docs.size)
    }

    /** A map update from the server (MapUpdates) is the base the edit works on, as MapStore draws it; the asset is the last resort. */
    @Test
    fun thePublishedMapIsTheBaseBeforeTheAsset() {
        val files = Files0()
        val u = files.publishedDoc(site)
        u.parentFile!!.mkdirs()
        val doc = DocJson.parseObj(File(assets, EditConst.assetDoc(site)).readText(Charsets.UTF_8)).toMutableMap()
        doc["rev"] = 7
        u.writeText(DocJson.stringify(doc), Charsets.UTF_8)
        assertTrue(EditSetup.baseHash(files, site).startsWith("u:"))
        val b = EditSetup.base(files, site, null)!!
        assertEquals(7L, (b.tree["rev"] as Number).toLong())
        assertTrue(b.hash.startsWith("u:"))

        // an update this build cannot read: the shipped map
        u.writeText("{ not json", Charsets.UTF_8)
        assertEquals("a:", EditSetup.base(files, site, null)!!.hash)

        // a file pushed from the PC still wins over both
        val f = files.editedDoc(site)
        f.parentFile!!.mkdirs()
        f.writeText(File(assets, EditConst.assetDoc(site)).readText(Charsets.UTF_8), Charsets.UTF_8)
        assertTrue(EditSetup.base(files, site, null)!!.hash.startsWith("f:"))
    }

    /**
     * A site that is not in the app's assets but came in a country pack (decision 128): the edit reads the pack's map
     * and heights, and sees the pack change. Before this the mic said "not available" on every site but the shipped one.
     */
    @Test
    fun aDownloadedPackIsTheBaseOfItsSite() {
        val pack = "0123456789ab"
        val text = File(assets, EditConst.assetDoc(site)).readText(Charsets.UTF_8)
        var stamp = "1f"
        val files = object : EditFiles by Files0() {
            override fun shippedDoc(site: String): String? = if (site == pack) text else null
            override fun shippedHeights(site: String): String? =
                if (site == pack) File(assets, EditConst.assetHeights(this@EditMicModelTest.site)).takeIf { it.isFile }?.readText(Charsets.UTF_8) else null
            override fun shippedStamp(site: String): String = if (site == pack) stamp else ""
        }
        assertEquals(null, Files0().shippedDoc(pack))                    // the assets do not have it
        val b = EditSetup.base(files, pack, null)!!
        assertEquals("a:1f", b.hash)
        assertEquals("a:1f", EditSetup.baseHash(files, pack))
        assertTrue((b.tree["objects"] as Map<*, *>).isNotEmpty())
        if (File(assets, EditConst.assetHeights(site)).isFile) assertTrue(EditSetup.heights(files, pack) != null)
        stamp = "2a"                                                     // the pack was downloaded again
        assertEquals("a:2a", EditSetup.baseHash(files, pack))
        assertEquals(null, EditSetup.base(files, "ffffffffffff", null))  // a site the phone has no map of
    }

    /**
     * Spec 10 rules 18 + 21 with the server's 0a66793: "B3 closed" is a state report. From someone who rode B3 in
     * the last half hour it is sent with weight 2 and the card says it was counted; from far away it stays on the
     * phone and nothing is sent.
     */
    @Test
    fun aStateReportIsCountedOnlyFromSomeoneNear() {
        val submitting = EditClient(server.url, 1_000, 5_000, submitPath = "/v1/edit/submit")
        val now = System.currentTimeMillis()
        val rode = app.skiin.core.day.TrackPart(app.skiin.core.day.PartKind.MEASURED, "lift:b3", arrayOf(null, null),
            longArrayOf(now - 600_000, now - 300_000), doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0), 100.0)

        val m = model().apply { me = { null } }
        val near = EditMicModel(site, Files0(), submitting, scope).apply { me = { null }; track = { listOf(rode) }; onDoc = { docs.add(it) } }
        assertTrue(init(near))
        server.next = 200 to closeB3()
        onMain { near.say("הרכבל הזה סגור") }
        waitUi(near, "a proposal") { it is MicUi.Proposal }
        val before = server.requests.size
        server.next = 200 to """{"ok": true, "proposal": null, "status": "counted"}"""
        onMain { near.accept() }
        val counted = waitUi(near, "counted") { it is MicUi.Saved && it.noteHe != null } as MicUi.Saved
        assertEquals(app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_COUNTED, counted.noteHe)
        val sub = DocJson.parseObj(server.requests.drop(before).single())
        assertEquals(2L, (sub["weight"] as Number).toLong())

        // the same words from far away: saved on the phone, not sent
        File(dir, "files/edits").deleteRecursively()
        val far = EditMicModel(site, Files0(), submitting, scope).apply { me = { Pt(1e6, 1e6) }; onDoc = { docs.add(it) } }
        assertTrue(init(far))
        server.next = 200 to closeB3()
        onMain { far.say("הרכבל הזה סגור") }
        waitUi(far, "a proposal") { it is MicUi.Proposal }
        val before2 = server.requests.size
        onMain { far.accept() }
        val kept = waitUi(far, "saved") { it is MicUi.Saved } as MicUi.Saved
        assertEquals(app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_FAR, kept.noteHe)
        Thread.sleep(300)
        assertEquals(before2, server.requests.size)
        assertFalse(b3Open(docs.last()))
        m.hashCode()
    }

    /** "B3 is open" where the map already shows it open changes nothing on the map, yet it is a report: weighed, sent. */
    @Test
    fun aReportOfTheStateTheMapAlreadyShowsIsStillSent() {
        val submitting = EditClient(server.url, 1_000, 5_000, submitPath = "/v1/edit/submit")
        val now = System.currentTimeMillis()
        val rode = app.skiin.core.day.TrackPart(app.skiin.core.day.PartKind.MEASURED, "lift:b3", arrayOf(null, null),
            longArrayOf(now - 600_000, now - 300_000), doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0), 100.0)
        val m = EditMicModel(site, Files0(), submitting, scope).apply { me = { null }; track = { listOf(rode) }; onDoc = { docs.add(it) } }
        assertTrue(init(m))
        server.next = 200 to answer("applied", listOf(linkedMapOf("op" to "set", "id" to "lift:b3",
            "props" to listOf(linkedMapOf("k" to "state", "v" to "open")), "because" to "")), "B3 פתוח.", focus = listOf("lift:b3"))
        onMain { m.say("הרכבל הזה פתוח") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        val before = server.requests.size
        server.next = 200 to """{"ok": true, "proposal": null, "status": "counted"}"""
        onMain { m.accept() }
        val saved = waitUi(m, "counted") { it is MicUi.Saved && it.noteHe != null } as MicUi.Saved
        assertEquals(app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_COUNTED, saved.noteHe)
        val sub = DocJson.parseObj(server.requests.drop(before).single())
        assertEquals(2L, (sub["weight"] as Number).toLong())
        assertEquals(mapOf("lift:b3" to 2L), sub["reports"])

        // the same again: the server already has it ("noted"), and the card says so
        server.next = 200 to answer("applied", listOf(linkedMapOf("op" to "set", "id" to "lift:b3",
            "props" to listOf(linkedMapOf("k" to "state", "v" to "open")), "because" to "")), "B3 פתוח.", focus = listOf("lift:b3"))
        onMain { m.dismiss(); m.say("הרכבל הזה פתוח") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        server.next = 200 to """{"ok": true, "proposal": null, "status": "noted"}"""
        onMain { m.accept() }
        val noted = waitUi(m, "noted") { it is MicUi.Saved && it.noteHe != null } as MicUi.Saved
        assertEquals(app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_NOTED, noted.noteHe)
    }

    @Test
    fun anAskKeepsTheBoxOpenAndAPickSendsTheSameWordsWithTheObjectSelected() {
        val m = model()
        assertTrue(init(m))
        server.next = 200 to answer("ask", reply = "", ask = linkedMapOf("question_he" to "איזה רכבל?", "options" to listOf("lift:b3", "lift:a1")))
        onMain { m.say("תסגור את הרכבל") }
        val t = waitUi(m, "an ask") { it is MicUi.Typing } as MicUi.Typing
        assertEquals("איזה רכבל?", t.askHe)
        assertEquals(listOf("lift:b3", "lift:a1"), t.options.map { it.id })
        assertTrue(t.options[0].label.startsWith("B3"))

        server.next = 200 to closeB3()
        onMain { m.pick(t.options[0]) }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        val sent = DocJson.parseObj(server.requests.last())
        // the same words with the object named (distinct words: a dry harness would send the same question back)
        assertEquals(EditTexts.pickSay("תסגור את הרכבל", t.options[0].label), sent["say"])
        assertTrue((sent["say"] as String).startsWith("תסגור את הרכבל — B3"))
        assertEquals("lift:b3", (sent["context"] as Map<String, Any?>)["selected"])
    }

    @Test
    fun wordsSaidWhileLoadingAreSentWhenReady() {
        val m = model()
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }                    // e.g. a speech result delivered right after a recreation
        assertEquals(MicUi.Thinking("הרכבל הזה סגור"), m.ui)
        assertTrue(init(m))
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        assertEquals(1, server.requests.size)
    }

    @Test
    fun cancelFreesTheMicAtOnce() {
        val m = model()
        assertTrue(init(m))
        server.delayMs = 4_000
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "thinking") { it is MicUi.Thinking }
        Thread.sleep(200)
        onMain { m.cancel() }
        server.delayMs = 0
        server.next = 200 to answer("noop", reply = "כלום.")
        val t0 = System.currentTimeMillis()
        onMain { m.say("כלום") }
        val r = waitUi(m, "noop") { it is MicUi.Message } as MicUi.Message
        assertEquals("כלום.", r.textHe)
        assertTrue("the new request waited ${System.currentTimeMillis() - t0} ms for the cancelled one", System.currentTimeMillis() - t0 < 2_500)
    }

    @Test
    fun aQuickCancelAfterAcceptKeepsTheAccept() {
        val m = model()
        assertTrue(init(m))
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        onMain { m.accept(); m.reject() }                     // a double tap: the reject comes too late
        waitUi(m, "saved") { it is MicUi.Saved }
        assertEquals(1, File(dir, "files/edits/$site.ops.jsonl").readLines().count { it.isNotBlank() })
    }

    @Test
    fun backClosesCardsOnly() {
        val m = model()
        assertTrue(init(m))
        assertFalse(m.backCloses)
        onMain { m.openText() }
        assertTrue(m.backCloses)
        onMain { m.dismiss() }
        assertEquals(MicUi.Idle, m.ui)
        assertFalse(m.backCloses)
    }

    @Test
    fun editFoldGivesTheMapLoaderThePersonalEdits() {
        val m = model()
        assertTrue(init(m))
        val text = File(assets, EditConst.assetDoc(site)).readText(Charsets.UTF_8)
        assertEquals("no personal edits: nothing to fold", null, EditFold.apply(Files0(), site, text))
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "a proposal") { it is MicUi.Proposal }
        onMain { m.accept() }
        waitUi(m, "saved") { it is MicUi.Saved }
        val folded = EditFold.apply(Files0(), site, text)!!
        assertFalse(b3Open(folded))
        assertEquals(docs.last(), folded)
    }

    @Test
    fun failuresAreShownInHebrew() {
        val m = model()
        assertTrue(init(m))
        server.next = 200 to answer("refused", reply = "")
        onMain { m.say("תמחק את הנהר") }
        assertEquals(CoreTexts.REFUSED, (waitUi(m, "refused") { it is MicUi.Message } as MicUi.Message).textHe)

        server.next = 200 to answer("applied", listOf(linkedMapOf("op" to "set", "id" to "lift:b3",
            "props" to listOf(linkedMapOf("k" to "colour", "v" to "כחול")), "because" to "")))
        onMain { m.say("כחול") }
        val inv = waitUi(m, "invalid") { it is MicUi.Message && it.textHe == CoreTexts.INVALID } as MicUi.Message
        assertTrue(inv.hintHe!!.contains("PROP"))

        server.next = 409 to """{"ok": false}"""
        onMain { m.say("שוב") }
        val rev = waitUi(m, "409") { it is MicUi.Message && it.textHe == CoreTexts.REV_MISMATCH } as MicUi.Message
        assertEquals(EditTexts.REV_HINT, rev.hintHe)

        val port = server.port
        server.close()
        val off = model(url = "http://127.0.0.1:$port")
        assertTrue(init(off))
        onMain { off.say("הרכבל הזה סגור") }
        val u = waitUi(off, "unreachable") { it is MicUi.Message } as MicUi.Message
        assertEquals(EditTexts.UNREACH_TITLE, u.textHe)
        assertTrue(u.retry)
        assertNotNull(u.hintHe)
    }

    @Test
    fun aCancelledRequestNeverComesBack() {
        val m = model()
        assertTrue(init(m))
        server.delayMs = 800
        server.next = 200 to closeB3()
        onMain { m.say("הרכבל הזה סגור") }
        waitUi(m, "thinking") { it is MicUi.Thinking }
        onMain { m.cancel() }
        assertEquals(MicUi.Idle, m.ui)
        // the next request waits for the cancelled one and gets its own answer
        server.next = 200 to answer("noop", reply = "אין מה לשנות.")
        onMain { m.say("כלום") }
        val r = waitUi(m, "noop") { it is MicUi.Message } as MicUi.Message
        assertEquals("אין מה לשנות.", r.textHe)
        Thread.sleep(300)
        assertEquals(r, m.ui)
        onMain { m.accept() }                                 // nothing pending: nothing stored
        Thread.sleep(200)
        assertFalse(File(dir, "files/edits/$site.ops.jsonl").exists())
    }

    /** HTTP/1.1 enough for EditClient: one request per connection, Content-Length bodies. */
    private class MiniServer : AutoCloseable {
        private val sock = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = sock.localPort
        val url = "http://127.0.0.1:$port"
        @Volatile var next: Pair<Int, String> = 200 to "{}"
        @Volatile var delayMs = 0L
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
            val path = lines[0].split(" ")[1]
            val n = lines.firstOrNull { it.lowercase().startsWith("content-length:") }?.substringAfter(':')?.trim()?.toInt() ?: 0
            val body = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(body, got, n - got)
                if (r < 0) break
                got += r
            }
            val (code, text) = if (path == "/health") 200 to """{"ok": true, "dry": true, "model": "m"}""" else {
                requests.add(body.toString(Charsets.UTF_8))
                next
            }
            if (delayMs > 0) Thread.sleep(delayMs)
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
        }
    }
}
