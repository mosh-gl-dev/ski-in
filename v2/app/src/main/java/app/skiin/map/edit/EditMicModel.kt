package app.skiin.map.edit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.edit.EditClient
import app.skiin.core.sitedoc.ops.edit.EditContext
import app.skiin.core.sitedoc.ops.edit.EditPhoto
import app.skiin.core.sitedoc.ops.edit.EditResult
import app.skiin.core.sitedoc.ops.edit.EditSession
import app.skiin.core.sitedoc.ops.edit.EditStep
import app.skiin.core.sitedoc.ops.edit.FoldedDoc
import app.skiin.core.sitedoc.ops.edit.PendingMark
import app.skiin.core.sitedoc.ops.edit.PendingMarks
import app.skiin.core.sitedoc.ops.edit.PendingStore
import app.skiin.core.sitedoc.ops.edit.PersonalLayer
import app.skiin.core.sitedoc.ops.edit.SentProposal
import app.skiin.core.sitedoc.ops.edit.Unreach
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** An object the model asked about: its id and the label to show ("B3 Idjochbahn"). */
data class MicOption(val id: String, val label: String)

enum class MicTone { Info, Warn, Bad }

/** What the edit microphone shows. Every text is Hebrew and ready to show. */
sealed class MicUi {
    /** Reading the rules and the doc. The button is shown, not yet usable. */
    data object Loading : MicUi()

    /** The edit cannot work in this build ([reasonHe]); the button is shown disabled. */
    data class Off(val reasonHe: String) : MicUi()

    /** Only the button. */
    data object Idle : MicUi()

    /** The text box is open. [askHe] / [options]: the model asked which object; [noteHe]: e.g. no recognizer. */
    data class Typing(
        val askHe: String? = null,
        val options: List<MicOption> = emptyList(),
        val noteHe: String? = null,
        val askedSay: String? = null,
    ) : MicUi()

    /** A photo is ready to send ([EditMicModel.photoThumb] shows it): words may be added, or it goes as it is. */
    data class Photo(val noteHe: String? = null) : MicUi()

    /** Waiting for the server ("חושב…" with cancel). */
    data class Thinking(val say: String) : MicUi()

    /** A validated proposal: accept or cancel. */
    data class Proposal(val say: String, val replyHe: String, val summaryHe: List<String>) : MicUi()

    /** Stored; [summaryHe] = what changed. Undo is offered while [EditMicModel.undoOpen]. */
    /** [noteHe]: what became of it on the server ("הדיווח נספר. תודה"), or why it stayed on the phone; null while unknown. */
    data class Saved(val messageHe: String, val summaryHe: List<String>, val warningsHe: List<String>, val noteHe: String? = null) : MicUi()

    /** A reason or a result in words. [retry] = the same words can be sent again. */
    data class Message(
        val textHe: String,
        val hintHe: String? = null,
        val tone: MicTone = MicTone.Info,
        val retry: Boolean = false,
        val lines: List<String> = emptyList(),
    ) : MicUi()
}

/**
 * The state and the steps of the edit microphone for one site. Plain Kotlin over core's EditSession, so it runs in a
 * PC unit test; [EditMic] only draws [ui] and forwards taps.
 *
 * Life: on the phone it lives in an activity-scoped ViewModel ([EditMicStore]), so a rotation or leaving the map
 * screen keeps the proposal, a request in flight, the undo window and the question card; [run] is restarted by the
 * screen while it is STARTED and checks the files again at once. Process death drops it (nothing is lost: the layer
 * only changes on accept, atomically).
 *
 * Threading: every public method is called on the main thread and returns at once; the work runs in [scope] with
 * file and network work on [io]. A request holds no lock while it waits for the network: a newer request or
 * [cancel] supersedes it at once (EditSession.cancel closes its call) and a late answer is dropped by its token.
 * Accept, undo and the file watch share [lock] (all local and short).
 */
class EditMicModel(
    val site: String,
    private val files: EditFiles,
    private val client: EditClient,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var ui: MicUi by mutableStateOf(MicUi.Loading)
        private set

    /** True while "בטל שינוי אחרון" is offered (for [EditConst.UNDO_WINDOW_MS] after an accept). */
    var undoOpen: Boolean by mutableStateOf(false)
        private set

    /** False after the phone showed it has no speech recognizer: the button then opens the text box. */
    var voice: Boolean by mutableStateOf(true)
        private set

    /** The small picture of the photo on the photo card (null: none, or it could not be drawn). */
    var photoThumb: ImageBitmap? by mutableStateOf(null)
        private set

    /**
     * The objects of my proposals that the server took for review and has not decided yet: the map draws them dashed
     * with "ממתין לאישור" (spec 11; spec 10, rule 21), on this phone only, until a decision or for 30 days.
     */
    var pending: List<PendingMark> by mutableStateOf(emptyList())
        private set

    /** Set by the composable on every composition (the latest lambdas of the screen). */
    var focus: () -> Pt? = { null }
    var me: () -> Pt? = { null }
    /** Today's clean track on this site, for the weight of a report (spec 10, rule 18). Read off the UI thread; never sent. */
    var track: () -> List<app.skiin.core.day.TrackPart> = { emptyList() }
    var view: () -> EditView? = { null }
    var onDoc: (String) -> Unit = {}

    private val lock = Mutex()
    @Volatile private var ops: DocOps? = null
    @Volatile private var heights: DocHeights? = null
    @Volatile private var base: BaseDoc? = null
    @Volatile private var session: EditSession? = null
    @Volatile private var seenBaseHash: String? = null
    /** (base hash, layer hash) of the last doc handed to [onDoc]; null = none handed yet. */
    @Volatile private var emitted: Pair<String, String>? = null
    /** True once the rules, the doc and the layer are read. */
    private var ready = false
    /** Why the edit is off (the disabled button comes back after the reason was shown). */
    private var offReason: String? = null
    /** Words that came while still loading (e.g. a speech result delivered right after a recreation). */
    private var pendingSay: Triple<String, String?, EditPhoto?>? = null
    /** The photo of the photo card, before it is sent. */
    private var attached: EditPhoto? = null
    /** The photo of the last request (sent again by retry and by a pick of an answer to its question). */
    private var lastPhoto: EditPhoto? = null
    private var photoJob: Job? = null
    private var sayJob: Job? = null
    /** Bumped by every request and by [cancel]: only the answer of the current token is shown. */
    private var sayToken = 0L
    private var stepJob: Job? = null
    private var undoJob: Job? = null
    private var lastSay: String? = null
    private var lastSelected: String? = null
    /** Which of my proposals wait for a decision: a file next to the personal layer, never sent anywhere. */
    private val sentStore = PendingStore(EditSetup.sentFile(files, site))
    /** What [pending] was last made from (base, layer and the waiting proposals); null = nothing waits. */
    @Volatile private var pendingKey: String? = null

    // ---------------------------------------------------------------- life

    /**
     * Reads the rules, the base doc and the personal layer (once); hands the folded doc to [onDoc] once when the
     * layer has edits (so personal edits survive a restart); then watches the base doc and the personal file by
     * content and hands the doc over again when either changes. Runs until cancelled; the screen runs it while it
     * is STARTED (repeatOnLifecycle), so nothing is polled in the background, and a restart checks at once.
     */
    suspend fun run() {
        if (!init()) return
        watchOnce()
        while (true) {
            delay(EditConst.WATCH_MS)
            watchOnce()
        }
    }

    /** The setup part of [run] (does the work once). False when the edit is off. */
    suspend fun init(): Boolean {
        if (ready) return true
        if (offReason != null) return false
        val o = ops ?: run {
            val setup = withContext(io) { EditSetup.engine(files) }
            if (setup is EngineSetup.Off) {
                off(setup.reasonHe)
                return false
            }
            (setup as EngineSetup.Ready).ops.also { ops = it }
        }
        val ok = lock.withLock {
            withContext(io) {
                heights = EditSetup.heights(files, site)
                seenBaseHash = EditSetup.baseHash(files, site)
                val b = EditSetup.base(files, site, null) ?: return@withContext false
                base = b
                session = newSession(o, b)
                true
            }
        }
        if (!ok) {
            off(EditTexts.NO_MAP)
            return false
        }
        ready = true
        if (ui == MicUi.Loading) ui = MicUi.Idle
        emitIfChanged(force = false)
        refreshPending()
        pendingSay?.let { (w, sel, p) ->
            pendingSay = null
            say(w, sel, p)
        }
        return true
    }

    /** One check of the watch loop (public for tests). */
    suspend fun watchOnce() {
        if (session == null || !lock.tryLock()) return         // an accept or undo is running: check again next time
        var baseChanged = false
        try {
            withContext(io) {
                val h = EditSetup.baseHash(files, site)
                if (h != seenBaseHash) {
                    seenBaseHash = h
                    val b = EditSetup.base(files, site, base)
                    if (b != null && b.hash != base?.hash) {
                        base = b
                        session?.cancel()
                        session = newSession(ops!!, b)
                        baseChanged = true
                    }
                }
            }
        } finally {
            lock.unlock()
        }
        if (baseChanged) {
            // a photo being prepared does not depend on the doc: it goes on to its card
            if (ui is MicUi.Proposal || (ui is MicUi.Thinking && photoJob?.isActive != true)) {
                sayToken++
                ui = MicUi.Message(EditTexts.BASE_CHANGED, tone = MicTone.Warn, retry = true)
            }
        }
        // MapStore.load folds the personal layer itself (EditFold.apply), so its own reloads keep the edits:
        // the doc is handed over only when the base or the layer really changed.
        emitIfChanged(force = false)
        // the marks of my waiting proposals follow the same check: a decision, the 30 days, an undo, a new base
        refreshPending()
    }

    /**
     * Makes [pending] again when the base doc, the personal layer or the list of waiting proposals changed. With no
     * waiting proposal (nearly always) it costs one look for a file.
     */
    private suspend fun refreshPending() {
        val s = session ?: return
        val o = ops ?: return
        val b = base ?: return
        val now = clock()
        val shownKey = pendingKey
        val next: PendingResult? = withContext(io) {
            try {
                val sent = sentStore.live(now)                 // a proposal older than 30 days leaves the file here
                if (sent.isEmpty()) PendingResult(null, emptyList()) else {
                    val key = b.hash + "|" + s.layer.contentHash() + "|" + sent.hashCode()
                    if (key == shownKey) null else {
                        val doc = s.current()
                        PendingResult(key, PendingMarks.of(o, doc.effective, s.layer.batches(), doc.report.applied, sent, now))
                    }
                }
            } catch (_: Exception) {
                null                                           // the map keeps the marks it shows
            }
        }
        if (next != null) showPending(next)
    }

    /** What [refreshPending] worked out: the marks, and the key of what they were made of (null: nothing waits). */
    internal class PendingResult(val key: String?, val marks: List<PendingMark>)

    /** The marks the map shows now with their key (internal for tests). */
    internal fun pendingShown(): PendingResult = PendingResult(pendingKey, pending)

    /**
     * Shows the result of one [refreshPending]. The key is written here, in the same step as the marks and never
     * before them: refreshes can overlap (the watch, the answer of a submit, an undo), and when an older one ends
     * last its old marks come with their old key, so the next check sees that the key is not the real one and makes
     * them again. Written apart, the new key could stay with the old marks, and the check would leave them for good.
     */
    internal fun showPending(r: PendingResult) {
        pendingKey = r.key
        if (!(r.marks.isEmpty() && pending.isEmpty())) pending = r.marks
    }

    private fun off(reasonHe: String) {
        offReason = reasonHe
        val words = pendingSay
        pendingSay = null
        ui = if (words != null) MicUi.Message(EditTexts.OFF_SHORT, reasonHe, MicTone.Warn) else MicUi.Off(reasonHe)
    }

    private fun newSession(o: DocOps, b: BaseDoc): EditSession {
        val layer = PersonalLayer(EditSetup.personalFile(files, site), site)
        return EditSession(site, o, b.tree, heights, layer, client)
    }

    /**
     * Hands the folded doc to [onDoc] when the base or the layer changed since the last one, and the layer has edits
     * (or a folded doc was handed before: then removing the file must show the plain doc again). True when handed.
     */
    private suspend fun emitIfChanged(force: Boolean): Boolean {
        val s = session ?: return false
        val b = base ?: return false
        val doc = withContext(io) {
            val key = b.hash to s.layer.contentHash()
            if (!force && key == emitted) return@withContext null
            if (s.layer.batches().isEmpty() && emitted == null) return@withContext null
            s.current()
        } ?: return false
        return emit(doc, b.hash)
    }

    /** Checks that the map can read [doc] and hands it over. False when it cannot (the map keeps what it shows). */
    private suspend fun emit(doc: FoldedDoc, baseHash: String): Boolean {
        val ok = withContext(io) { try { SiteDocParser.parse(doc.json); true } catch (_: Exception) { false } }
        emitted = baseHash to doc.layerHash
        if (!ok) {
            ui = MicUi.Message(EditTexts.DOC_BROKEN, tone = MicTone.Bad)
            return false
        }
        onDoc(doc.json)
        return true
    }

    // ---------------------------------------------------------------- the steps

    /** The microphone could not start (no recognizer): open the text box and send the button there from now on. */
    fun noRecognizer() {
        voice = false
        ui = MicUi.Typing(noteHe = EditTexts.NO_RECOGNIZER)
    }

    /** The recognizer came back without words. */
    fun notHeard() {
        ui = MicUi.Typing(noteHe = EditTexts.NOT_HEARD)
    }

    /** The recognizer closed at once, without listening (CANCELED within [EditConst.SPEECH_DEAD_MS]). */
    fun speechDead() {
        ui = MicUi.Typing(noteHe = EditTexts.SPEECH_DEAD)
    }

    /** The recognizer needs the network and could not reach it. */
    fun speechNoNetwork() {
        ui = MicUi.Typing(noteHe = EditTexts.SPEECH_NO_NETWORK)
    }

    fun openText() {
        if (ui is MicUi.Off || ui == MicUi.Loading) return
        val t = ui
        if (t !is MicUi.Typing) ui = MicUi.Typing()
    }

    /** Back to the button (closes a card or the text box). A pending proposal is dropped, a request cancelled. */
    fun dismiss() {
        val r = offReason
        when {
            r != null -> ui = MicUi.Off(r)
            ui is MicUi.Proposal -> reject()
            ui is MicUi.Thinking -> cancel()
            ui is MicUi.Photo -> {
                dropPhoto()
                ui = MicUi.Idle
            }
            ui != MicUi.Loading -> ui = MicUi.Idle
        }
    }

    /** True while system back should close what the microphone shows (a card, the text box, "חושב…"). */
    val backCloses: Boolean
        get() = ui.let {
            it is MicUi.Typing || it is MicUi.Proposal || it is MicUi.Saved || it is MicUi.Message || it is MicUi.Thinking ||
                it is MicUi.Photo
        }

    // ---------------------------------------------------------------- the photo

    /**
     * A photo was taken or picked: [prepare] turns it into what is sent (it reads and re-encodes the file; it runs on
     * [io] and returns null when the photo cannot be read). Shows "מכין את התמונה…", then the photo card.
     */
    fun photo(prepare: () -> PreparedPhoto?) {
        if (offReason != null) {
            explainOff()
            return
        }
        val token = ++sayToken
        photoJob?.cancel()
        ui = MicUi.Thinking(EditTexts.PHOTO_READING)
        photoJob = scope.launch {
            val p = try { withContext(io) { prepare() } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (token != sayToken) return@launch               // cancelled meanwhile
            if (p == null) {
                ui = MicUi.Message(EditTexts.PHOTO_BAD, tone = MicTone.Warn)
                return@launch
            }
            attached = p.photo
            photoThumb = p.thumb
            ui = MicUi.Photo()
        }
    }

    /** Sends the photo of the photo card with [words] (may be empty: the photo is the request). */
    fun sendPhoto(words: String) {
        val p = attached ?: return
        say(words, null, p)
    }

    /** Neither a camera app nor a photo picker on this phone. */
    fun noPhotoApp() {
        ui = MicUi.Message(EditTexts.NO_PHOTO_APP, tone = MicTone.Warn)
    }

    private fun dropPhoto() {
        attached = null
        photoThumb = null
    }

    /** Shows the reason the microphone is off. */
    fun explainOff() {
        val r = offReason ?: return
        ui = MicUi.Message(EditTexts.OFF_SHORT, r, MicTone.Warn)
    }

    /**
     * Sends [text]. An answer to a question of the model goes as a new request: the server keeps the turns of the
     * site, so the question is in the context of the next turn. [selected] = the object the user picked.
     * Words that come while the rules are still loading are kept and sent when they are ready.
     */
    fun say(text: String, selected: String? = null, photo: EditPhoto? = null) {
        val words = text.trim()
        if (offReason != null) {
            explainOff()
            return
        }
        if (words.isEmpty() && photo == null) {
            notHeard()
            return
        }
        dropPhoto()
        val s = session
        if (!ready || s == null) {
            pendingSay = Triple(words, selected, photo)
            ui = MicUi.Thinking(words)
            return
        }
        lastSay = words
        lastSelected = selected
        lastPhoto = photo
        val v = runCatching { view() }.getOrNull()?.takeIf { it.spanM.isFinite() && it.spanM > 0 && it.headingDeg.isFinite() }
        val ctx = if (v == null) EditContext(focus = point(focus), me = point(me), selected = selected)
        else EditContext(focus = point(focus), me = point(me), spanM = v.spanM, headingDeg = v.headingDeg, selected = selected)
        val token = ++sayToken
        sayJob?.cancel()
        ui = MicUi.Thinking(words)
        sayJob = scope.launch {
            val next = try {
                withContext(io) { show(s, EditTexts.quote(words, photo != null), words, s.say(words, ctx, photo)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MicUi.Message(EditTexts.FAILED, e.javaClass.simpleName, MicTone.Bad, retry = true)
            }
            if (token != sayToken) return@launch               // cancelled or superseded: nothing to show
            if (session !== s) {                               // the base doc changed while waiting
                ui = MicUi.Message(EditTexts.BASE_CHANGED, tone = MicTone.Warn, retry = true)
                return@launch
            }
            if (next != null) ui = next
        }
    }

    private fun point(f: () -> Pt?): Pt? = try { f() } catch (_: Exception) { null }

    /**
     * Picks one of the objects the model asked about: the same words with the object named, and its id selected.
     * (Distinct words, so a dry harness that answers by the sentence does not send the same question back.)
     */
    fun pick(o: MicOption) {
        // the asked words + " — " + the label must fit the server's 300: the words give way, the label never does
        val room = app.skiin.core.sitedoc.ops.edit.EditConst.REQ_MAX -
            app.skiin.core.sitedoc.ops.edit.EditClean.serverLength(EditTexts.pickSay("x", o.label)) + 1
        val asked = (ui as? MicUi.Typing)?.askedSay?.let { app.skiin.core.sitedoc.ops.edit.EditClean.cut(it.trim(), maxOf(0, room)).trim() }
        say(EditTexts.pickSay(asked, o.label), selected = o.id, photo = lastPhoto)
    }

    /** Sends the last words (and photo) again (after a transport failure). */
    fun retry() {
        lastSay?.let { say(it, lastSelected, lastPhoto) }
    }

    /** Leaves "חושב…" at once: the request is cancelled (its connection closed) and its answer never shown. */
    fun cancel() {
        sayToken++
        pendingSay = null
        photoJob?.cancel()
        photoJob = null
        sayJob?.cancel()
        sayJob = null
        session?.cancel()
        ui = MicUi.Idle
    }

    fun accept() {
        if (ui !is MicUi.Proposal || stepJob?.isActive == true) return
        stepJob = scope.launch {
            lock.withLock {
                val s = session ?: return@withLock
                val step = try { withContext(io) { s.accept(runCatching { track() }.getOrDefault(emptyList())) } } catch (e: Exception) {
                    ui = MicUi.Message(EditTexts.FAILED, e.javaClass.simpleName, MicTone.Bad)
                    return@withLock
                }
                when (step) {
                    is EditStep.Done -> {
                        val shown = emit(step.doc, base?.hash ?: "")
                        val saved = MicUi.Saved(step.messageHe, step.summaryHe, step.doc.warningsHe, step.notSentHe)
                        if (shown) ui = saved
                        openUndo()
                        step.submit?.let { sub ->
                            // the server's review queue: best effort, off the UI path; the edit is already the user's own
                            scope.launch {
                                val r = withContext(io) { runCatching { client.submit(sub.serverBatch, sub.weight, reports = sub.reports) }.getOrNull() }
                                val status = ((r as? app.skiin.core.sitedoc.ops.edit.EditClient.Raw.Answer)?.json?.get("status") as? String)
                                if (status == "review" && sub.localBatch.isNotEmpty()) {
                                    // the server took it for review: from now the change is marked "ממתין לאישור" on my map
                                    val pid = (r as? EditClient.Raw.Answer)?.json?.get("proposal") as? String ?: ""
                                    val sent = SentProposal(sub.localBatch, pid, clock(), sub.reports.keys.toList())
                                    withContext(io) { runCatching { sentStore.add(sent) } }
                                    refreshPending()
                                }
                                runCatching { android.util.Log.i("EditMic", "submit ${sub.serverBatch} w=${sub.weight} report=${sub.report}: ${r?.javaClass?.simpleName} $status") }
                                val note = when (status) {
                                    "counted" -> app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_COUNTED
                                    "review" -> app.skiin.core.sitedoc.ops.edit.EditTexts.PROPOSAL_SENT
                                    "noted" -> app.skiin.core.sitedoc.ops.edit.EditTexts.REPORT_NOTED
                                    else -> refusedNote(r)
                                }
                                // only on the card of this very accept, if it is still up
                                if (note != null && ui === saved) ui = saved.copy(noteHe = note)
                            }
                        }
                    }
                    is EditStep.NotDone -> ui = MicUi.Message(step.messageHe, codesOf(step.errors.map { it.code }), MicTone.Warn)
                }
            }
        }
    }

    /** Drops the proposal. Too late while an accept is being stored (a quick אישור then ביטול keeps the accept). */
    fun reject() {
        if (stepJob?.isActive == true) return
        val s = session
        ui = MicUi.Idle
        if (s != null) scope.launch { lock.withLock { withContext(io) { if (s.pending != null) s.reject() } } }
    }

    fun undo() {
        val s = session ?: return
        if (stepJob?.isActive == true) return
        closeUndo()
        stepJob = scope.launch {
            lock.withLock {
                val step = try { withContext(io) { s.undo() } } catch (e: Exception) {
                    ui = MicUi.Message(EditTexts.FAILED, e.javaClass.simpleName, MicTone.Bad)
                    return@withLock
                }
                when (step) {
                    is EditStep.Done -> if (emit(step.doc, base?.hash ?: "")) ui = MicUi.Message(step.messageHe, lines = step.summaryHe)
                    is EditStep.NotDone -> ui = MicUi.Message(step.messageHe, codesOf(step.errors.map { it.code }), MicTone.Warn)
                }
            }
            refreshPending()                                   // an undone proposal is off my map: its mark goes with it
        }
    }

    /**
     * The server refused the submit with its own words (429 "שלחת היום 20 הצעות…", 410 expired): they go on the card.
     * A transport failure (no signal) says nothing: the edit is the user's own either way.
     */
    private fun refusedNote(r: EditClient.Raw?): String? {
        val e = ((r as? EditClient.Raw.Failed)?.result as? EditResult.HttpError) ?: return null
        if (e.code !in 400..499) return null
        val he = e.he.ifBlank { runCatching { app.skiin.core.sitedoc.ops.DocJson.parseObj(e.body)["he"] as? String }.getOrNull() ?: "" }
        return app.skiin.core.sitedoc.ops.edit.EditClean.display(he).takeIf { it.isNotBlank() }
            ?: app.skiin.core.sitedoc.ops.edit.EditTexts.NOT_SENT
    }

    private fun openUndo() {
        undoJob?.cancel()
        undoOpen = true
        undoJob = scope.launch {
            delay(EditConst.UNDO_WINDOW_MS)
            undoOpen = false
            if (ui is MicUi.Saved) ui = MicUi.Idle
        }
    }

    private fun closeUndo() {
        undoJob?.cancel()
        undoJob = null
        undoOpen = false
    }

    // ---------------------------------------------------------------- results in words

    /** An outcome of EditSession.say as what to show (null: nothing). Runs on [io] (labels read the doc). */
    private fun show(s: EditSession, shown: String, say: String, r: EditResult): MicUi? = when (r) {
        is EditResult.Applied -> MicUi.Proposal(shown, r.messageHe, r.proposal.summaryHe)
        is EditResult.Ask -> MicUi.Typing(
            askHe = r.messageHe, options = r.options.map { MicOption(it, s.labelOf(it)) }, askedSay = say,
        )
        is EditResult.Noop -> MicUi.Message(r.messageHe)
        is EditResult.Refused -> MicUi.Message(r.messageHe, tone = MicTone.Warn)
        is EditResult.Invalid -> MicUi.Message(
            r.messageHe, listOfNotNull(r.replyHe.ifBlank { null }, codesOf(r.errors.map { it.code })).joinToString("\n"),
            MicTone.Warn,
        )
        is EditResult.Unreachable -> MicUi.Message(
            if (r.why == Unreach.TIMEOUT) r.messageHe else EditTexts.UNREACH_TITLE, EditTexts.unreachHint(r.why), MicTone.Bad,
            retry = true,
        )
        is EditResult.HttpError -> MicUi.Message(
            r.messageHe, if (r.code == 409) EditTexts.REV_HINT else null, MicTone.Bad, retry = r.code != 409,
        )
        EditResult.Cancelled -> null
    }

    private fun codesOf(c: List<String>): String? = if (c.isEmpty()) null else EditTexts.codes(c)
}
