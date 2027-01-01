package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocError
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.FoldReport
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.renderText
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** The doc to draw: base + personal layer, folded. [json] = Render.renderText (what MapStore parses). */
class FoldedDoc(
    val json: String,
    val effective: JMap,
    /** Applied / reverted / rejected batches and orphans (ops on objects gone from the doc). */
    val report: FoldReport,
    /** Lines of the personal file that were skipped. */
    val broken: List<BrokenLine>,
    /** The personal file's content hash this fold was made from. */
    val layerHash: String,
) {
    /**
     * Hebrew notes for the user about skipped lines, whole batches the fold refused (made on another doc rev that no
     * longer takes them) and orphans, empty when all is well.
     */
    val warningsHe: List<String>
        get() = listOfNotNull(
            broken.size.takeIf { it > 0 }?.let { EditTexts.brokenLines(it) },
            report.rejected.count { it.layer == "personal" }.takeIf { it > 0 }?.let { EditTexts.rejected(it) },
            report.orphans.size.takeIf { it > 0 }?.let { EditTexts.orphans(it) },
        )
}

/** accept() / reject() / undo(). */
sealed class EditStep {
    abstract val messageHe: String

    /** Stored; [doc] is the new folded doc. [summaryHe] = what changed (for undo: what came back). */
    class Done(
        val doc: FoldedDoc,
        val summaryHe: List<String>,
        override val messageHe: String,
        /** After an accept: what to hand to the server's review queue (EditClient.submit), off the UI path. */
        val submit: Submit? = null,
        /** Why nothing goes to the server although it answered (a state report from far away), else null. */
        val notSentHe: String? = null,
    ) : EditStep()

    /**
     * [serverBatch] = the server's batch id from the answer; [weight] 2 when the skier was at the place, else 1
     * ([EditWeight]; with state reports in the batch, the lowest of theirs, at least 1); [reports] = each state
     * report's own weight 0-2 by object id (EditReport), 0 = not near: the server should not count that one;
     * [report] = only state reports: the server counts them as answers and stores no proposal.
     */
    data class Submit(
        val serverBatch: String, val weight: Int, val report: Boolean = false, val reports: Map<String, Int> = emptyMap(),
        /** The id of the batch as it was stored in the personal layer: the phone marks it "ממתין לאישור" ([PendingStore]). */
        val localBatch: String = "",
    )

    /** Nothing stored ([errors] when validation failed, e.g. the layer changed under a pending proposal). */
    class NotDone(override val messageHe: String, val errors: List<DocError> = emptyList()) : EditStep()
}

/**
 * One site's AI edit flow on the phone: say -> request -> validated proposal (diff classes + a Hebrew summary) ->
 * accept (append to the personal layer, fold, Render.renderText) or reject; undo (a revert batch); the current
 * folded doc.
 *
 * Inputs from the app: [ops] (rules.json, models, ops_schema.json, batch_schema.json from assets/edit), the base doc
 * tree ([base], assets/maps/<site>.doc.json), its heights grid (assets/maps/<site>.heights.json, HeightsGrid), the
 * personal file and the client.
 *
 * Threading: meant for ONE UI caller. Every method is blocking and must run off the main thread; [say] waits for
 * the network (at most 3 s + 60 s in all, a watchdog deadline). State changes are synchronized on this object, and
 * the network wait holds no lock, so [current], [accept], [undo] or [cancel] from another thread are safe and never
 * wait for the network; the answer of [say] is validated against the layer as it is when the answer arrives. A
 * newer [say] or a [cancel] supersedes a running one: its call is closed and it returns [EditResult.Cancelled]
 * without touching the pending proposal.
 *
 * [say] never throws: a context value that is not finite is treated as unknown ([EditContext.finite]), and anything
 * unexpected in building the request or checking the answer is an [EditResult.Invalid] with a Hebrew text.
 */
class EditSession(
    val site: String,
    private val ops: DocOps,
    private val base: JMap,
    private val heights: DocHeights?,
    val layer: PersonalLayer,
    private val client: EditClient = EditClient(),
    private val newBatchId: () -> String = defaultBatchIds(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Where "today" is for state reports (spec 10: the site's day; the phone is at the site when it reports). */
    private val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    constructor(site: String, ops: DocOps, base: JMap, heights: DocHeights?, dir: File, client: EditClient = EditClient()) :
        this(site, ops, base, heights, PersonalLayer(File(dir, EditConst.personalFileName(site)), site), client)

    val baseRev: Long = (base["rev"] as? Number)?.toLong() ?: 1L

    private var folded: FoldedDoc? = null
    private var lastFocus: List<String> = emptyList()
    private var pendingProposal: EditProposal? = null
    private var pendingHash: String? = null
    private var pendingAt = 0L
    /** Bumped by every [say] and [cancel]: an answer of an older generation is dropped. Lock-free, see [cancel]. */
    private val gen = java.util.concurrent.atomic.AtomicLong()
    private val inflight = java.util.concurrent.atomic.AtomicReference<EditClient.Call?>()

    /** The proposal waiting for accept() / reject(), if any. */
    val pending: EditProposal? @Synchronized get() = pendingProposal

    /** Base + personal layer, folded (cached by the layer's content; a pushed or changed file is folded again). */
    @Synchronized
    fun current(): FoldedDoc {
        sweepReports()
        val h = layer.contentHash()
        folded?.let { if (it.layerHash == h) return it }
        val ctx = DocCtx(EditConst.SPAN_M_DEFAULT, heights = heights)   // replay uses res: the context does not matter
        val (eff, rep) = layer.fold(ops, base, ctx)
        return FoldedDoc(renderText(eff), eff, rep, layer.broken(), h).also { folded = it }
    }

    private var sweptDay: java.time.LocalDate? = null

    /**
     * Spec 12 ("שלוש רמות של שינוי"): open / closed are states of a day, never a lasting change. A batch of state
     * reports only (EditReport) from before today leaves the personal layer, so tomorrow the map shows the state the
     * server publishes again. Checked once a day; a mixed batch (a report and a lasting change) stays.
     */
    private fun sweepReports() {
        val now = clock()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (today == sweptDay) return
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val old = layer.batches().filter { b ->
            val t = (b["t"] as? Number)?.toLong() ?: return@filter false
            t < start && EditReport.of(b, base).pure
        }.mapNotNull { it["batch"] as? String }.toSet()
        try {
            layer.drop(old)
            sweptDay = today
        } catch (_: java.io.IOException) {
            // the file could not be written: the reports stay until the next try
        }
    }

    /** Hebrew label of an object of the current doc (for ask options). */
    @Synchronized
    fun labelOf(id: String): String {
        @Suppress("UNCHECKED_CAST")
        val o = (current().effective["objects"] as? Map<String, Map<String, Any?>>)?.get(id)
        return EditSummary.label(o, id)
    }

    /**
     * Sends [text] with [context] (and [photo], if any: the text may then be empty and goes as [EditConst.PHOTO_SAY])
     * and returns the validated outcome. An [EditResult.Applied] becomes the pending
     * proposal (any older one is dropped); anything else clears it, except [EditResult.Cancelled].
     *
     * The text is sent as stored: lone surrogates replaced, stripped as Python strips ([EditClean.say]). The request
     * carries this phone's focus point (`context.focus_point`, the point of the last turn's focus or null), and the
     * answer is validated with that same point.
     */
    fun say(text: String, context: EditContext, photo: EditPhoto? = null): EditResult {
        val say = EditClean.say(text).ifEmpty { if (photo != null) EditConst.PHOTO_SAY else "" }
        if (say.isEmpty()) return EditResult.Noop(EditTexts.EMPTY_SAY)
        // the server refuses outside 2-300 (400 bad_say): say so here, in words, and send nothing
        val len = EditClean.serverLength(say)
        if (len > EditConst.REQ_MAX) return EditResult.Noop(EditTexts.TOO_LONG)
        if (photo == null && len < EditConst.REQ_MIN) return EditResult.Noop(EditTexts.TOO_SHORT)
        val c = context.finite()
        val call = EditClient.Call()
        val my: Long
        val req: EditRequest
        synchronized(this) {
            my = gen.incrementAndGet()
            inflight.getAndSet(call)?.cancel()                 // a newer request supersedes the running one
            pendingProposal = null
            try {
                val fp = EditContext.focusPoint(ops, current().effective, heights, lastFocus)
                req = EditRequest(site, baseRev, say, c, newBatchId(), layer.batches(), focusPoint = fp, sendFocusPoint = true,
                    photo = photo)
                // the photo and a long personal layer together could pass the server's body limit (413): say so here
                if (photo != null && DocJson.stringify(req.json()).toByteArray(Charsets.UTF_8).size > EditConst.BODY_MAX) {
                    inflight.compareAndSet(call, null)
                    return EditResult.Noop(EditTexts.TOO_BIG)
                }
            } catch (e: Exception) {
                inflight.compareAndSet(call, null)
                return EditResult.Invalid(listOf(DocError("PHONE", null, e.toString())))
            }
        }
        val raw = try { client.send(req, call) } catch (e: Exception) {
            EditClient.Raw.Failed(EditClient.failure(e, false))
        }                                                      // no lock held while waiting
        synchronized(this) {
            inflight.compareAndSet(call, null)
            if (my != gen.get() || call.cancelled) return EditResult.Cancelled
            val r = try {
                when (raw) {
                    is EditClient.Raw.Failed -> raw.result
                    is EditClient.Raw.Answer -> {
                        val personal = layer.batches()
                        val eff = current().effective
                        val ctx = c.docCtxAt(ops, eff, heights, req.focusPoint)
                        when (val v = EditClient.validate(raw.json, req, ops, base, ctx, clock(), personal)) {
                            // ask options: only ids of this doc, so the card never offers an object that is not there
                            is EditResult.Ask -> v.copy(options = v.options.filter { DocOps.objects(eff).containsKey(it) })
                            else -> v
                        }
                    }
                }
            } catch (e: Exception) {
                EditResult.Invalid(listOf(DocError("PHONE", null, e.toString())))
            }
            // the harness takes the focus of its last turn as the next focus_point; the phone sends its own, and keeps
            // the same rule: an answer that applied (whatever happens to it later), else none
            if (raw is EditClient.Raw.Answer) lastFocus = if (r is EditResult.Applied) r.proposal.focus else emptyList()
            if (r is EditResult.Applied) {
                pendingProposal = r.proposal
                pendingHash = layer.contentHash()
                pendingAt = clock()
            }
            return r
        }
    }

    /**
     * Cancels a running [say] (any thread, the main thread too: no lock, no I/O here): it returns
     * [EditResult.Cancelled] at once and its connection is closed on the worker side.
     */
    fun cancel() {
        gen.incrementAndGet()
        inflight.getAndSet(null)?.cancel()
    }

    /**
     * Stores the pending proposal. When the personal layer is as it was at validation, the batch the phone resolved
     * then is appended; when it changed (an undo, a pushed file), the answer's batch is proposed again on the layer
     * as it is now, with the context it was validated with.
     */
    @Synchronized
    /**
     * [track]: today's clean track on this site (never sent; only the weight is), see [EditWeight]. Empty = only
     * where the phone was when the request was sent counts.
     */
    fun accept(track: List<TrackPart> = emptyList()): EditStep {
        val p = pendingProposal ?: return EditStep.NotDone(EditTexts.NO_PENDING)
        pendingProposal = null
        // spec 10 ("תוקף כרטיס הבנתי כך": 10 minutes); the server forgets the reading then too (410 expired)
        if (clock() - pendingAt > EditConst.PROPOSAL_VALID_MS) return EditStep.NotDone(EditTexts.EXPIRED)
        val layerNow = layer.batches()
        val prop = if (layer.contentHash() == pendingHash) p.proposal else ops.propose(base, emptyList(), layerNow, p.raw, p.ctx)
        if (!prop.ok) return EditStep.NotDone(EditTexts.INVALID, prop.errors)
        try {
            layer.append(prop.batch!!)
        } catch (e: Exception) {
            return EditStep.NotDone(EditTexts.SAVE_FAILED, listOf(DocError("IO", null, e.toString())))
        }
        val summary = EditSummary.lines(ops, prop.prev, prop.effective!!, prop.diff!!, prop.batch)
        val effective = prop.effective!!
        val now = clock()
        val liftTop = { id: String -> liftTopOf(effective, id) }
        // the touched objects: what the diff shows plus what the ops resolved to (a state the map already shows
        // changes nothing, yet it is still a report about that object)
        val touched = touchedOf(effective, prop.diff!!.values.flatten().toSet() + resIds(prop.batch))
        val w = EditWeight.of(touched, p.ctx.me, track, now, liftTop)
        // spec 10, rules 18 + 21: each state report is an answer weighed on its own; from someone who was not near it
        // (0) it stays on this phone's map. A lasting change is a proposal from anywhere (weight 1 at least).
        val reports = EditReport.of(prop.batch, prop.prev)
        val byId = touched.associateBy { it.id }
        val wr = reports.states.keys.associateWith { id -> byId[id]?.let { EditWeight.of(listOf(it), p.ctx.me, track, now, liftTop) } ?: 0 }
        val far = reports.pure && wr.values.all { it == 0 }
        val weight = if (wr.isEmpty()) maxOf(1, w) else maxOf(1, wr.values.min())
        val submit = p.serverBatch?.takeUnless { far }?.let { EditStep.Submit(it, weight, reports.pure, wr, prop.batch?.get("batch") as? String ?: "") }
        return EditStep.Done(current(), summary, EditTexts.ACCEPTED, submit, if (far && p.serverBatch != null) EditTexts.REPORT_FAR else null)
    }

    /** Drops the pending proposal; nothing is stored. */
    @Synchronized
    fun reject(): EditStep {
        val had = pendingProposal != null
        pendingProposal = null
        return if (had) EditStep.Done(current(), emptyList(), EditTexts.REJECTED) else EditStep.NotDone(EditTexts.NO_PENDING)
    }

    /**
     * Undo the last stored edit the user can see (PersonalLayer.undoLast: batches the fold refused or that change
     * nothing are skipped): appends a revert batch (never deletes a line). Clears a pending proposal.
     */
    @Synchronized
    fun undo(): EditStep {
        pendingProposal = null
        val ctx = DocCtx(EditConst.SPAN_M_DEFAULT, heights = heights)
        val meta = linkedMapOf<String, Any?>("device" to EditConst.DEVICE, "seq" to (layer.batches().size + 1).toLong(),
            "t" to clock(), "via" to "undo")
        val p = try {
            layer.undoLast(ops, base, ctx, newBatchId(), meta)
        } catch (e: Exception) {
            return EditStep.NotDone(EditTexts.SAVE_FAILED, listOf(DocError("IO", null, e.toString())))
        } ?: return EditStep.NotDone(EditTexts.NOTHING_TO_UNDO)
        if (!p.ok) return EditStep.NotDone(EditTexts.NOTHING_TO_UNDO, p.errors)
        // lastFocus stays: the harness rule is "the focus of the last turn", and an undo is no turn
        val summary = EditSummary.lines(ops, p.prev, p.effective!!, p.diff!!, p.batch)
        return EditStep.Done(current(), summary, EditTexts.UNDONE)
    }

    /**
     * Spec 10, rule 18 ([EditWeight]): each touched object with its anchor — a run's entry (the first point of its
     * first section), a lift's bottom station, or a point object's place.
     */
    private fun resIds(batch: Map<String, Any?>?): Set<String> =
        (batch?.get("res") as? List<*>).orEmpty().mapNotNull { ((it as? Map<*, *>)?.get("id") as? String)?.lowercase() }.toSet()

    private fun touchedOf(effective: Map<String, Any?>, ids: Set<String>): List<EditWeight.Touched> {
        @Suppress("UNCHECKED_CAST") val objs = effective["objects"] as? Map<String, Any?> ?: return emptyList()
        return ids.mapNotNull { id ->
            @Suppress("UNCHECKED_CAST") val o = objs[id] as? Map<String, Any?> ?: return@mapNotNull null
            try {
                when (o["kind"]) {
                    "run", "seg" -> {
                        val polys = ops.runPolys(o)
                        // the entry is the run's highest point (the server's sitegeo: max height over its samples)
                        val entry = (if (heights != null) try { ops.objPoint(o, heights, 1.0) } catch (_: Exception) { null } else null)
                            ?: polys.firstOrNull()?.firstOrNull()
                        EditWeight.Touched(id, entry, polys, isRun = true)
                    }
                    // spec 10 ("עבר קרוב"): 300 m from the run, or from the lift's bottom station; t=0 of the uphill line
                    "lift" -> EditWeight.Touched(id, ops.objPoint(o, heights, 0.0))
                    else -> EditWeight.Touched(id, ops.objPoint(o, heights, 0.0))
                }
            } catch (_: Exception) {
                EditWeight.Touched(id, null)
            }
        }
    }

    /** A lift's top station (t=1 of its uphill line), for "rode a lift leading to the run". */
    private fun liftTopOf(effective: Map<String, Any?>, id: String): Pt? {
        @Suppress("UNCHECKED_CAST") val o = (effective["objects"] as? Map<String, Any?>)?.get(id) as? Map<String, Any?> ?: return null
        if (o["kind"] != "lift") return null
        return try { ops.objPoint(o, heights, 1.0) } catch (_: Exception) { null }
    }

    companion object {
        /** `p-<ms base36>-<n>`: unique per phone (a batch id mints u: ids and names revert targets, used once). */
        fun defaultBatchIds(): () -> String {
            val n = AtomicLong()
            return { "p-${java.lang.Long.toString(System.currentTimeMillis(), 36)}-${n.incrementAndGet()}" }
        }
    }
}
