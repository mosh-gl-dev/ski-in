package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocError
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Orphan
import app.skiin.core.sitedoc.ops.Proposal
import app.skiin.core.sitedoc.ops.Pt
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownServiceException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Why the edit service could not be reached. */
enum class Unreach(val messageHe: String) {
    NO_SERVER(EditTexts.NO_SERVER),
    NO_PERMISSION(EditTexts.NO_PERMISSION),
    CLEARTEXT_BLOCKED(EditTexts.CLEARTEXT_BLOCKED),
    TIMEOUT(EditTexts.TIMEOUT),
}

/** A validated proposal: what accept() would store, and what it changes. Nothing is stored yet. */
class EditProposal(
    val say: String,
    /** The model's one Hebrew sentence. */
    val replyHe: String,
    /** The batch as made from the answer (no `res`): accept() proposes it again on the then-current layer. */
    val raw: JMap,
    /** The batch resolved by the phone (with `res`), against the layer at validation time. */
    val batch: JMap,
    /** Ids by change class (DocOps.CLASSES). */
    val diff: Map<String, List<String>>,
    /** One Hebrew line per change, e.g. "B3 Idjochbahn ייסגר". */
    val summaryHe: List<String>,
    /** Ids to highlight (tmp names of the answer resolved to their u: ids). */
    val focus: List<String>,
    /** Ops of the new batch that hit nothing (only possible on a rebase). */
    val orphans: List<Orphan>,
    val model: String,
    val proposal: Proposal,
    /** The ops context it was validated with (finger, me, focus point...): accept() re-resolves with it. */
    val ctx: DocCtx,
    /** The server's id of the batch it answered with (answer.batch.batch): what POST /v1/edit/submit takes. */
    val serverBatch: String? = null,
) {
    val summaryText: String get() = summaryHe.joinToString("\n")
}

/** The outcome of one spoken request. Every case carries the Hebrew text to show. */
sealed class EditResult {
    abstract val messageHe: String

    /** Validated on the phone and ready to accept or reject. */
    class Applied(val proposal: EditProposal) : EditResult() {
        override val messageHe: String
            get() = proposal.replyHe.ifBlank { proposal.summaryHe.firstOrNull() ?: EditTexts.NO_VISIBLE_CHANGE }
    }

    /** The request was cancelled (EditSession.cancel, or a newer request took its place). Nothing to show. */
    data object Cancelled : EditResult() {
        override val messageHe: String get() = EditTexts.CANCELLED
    }

    /** The model needs to know which object (options = candidate ids). */
    data class Ask(val questionHe: String, val options: List<String>, val replyHe: String = "") : EditResult() {
        override val messageHe: String get() = questionHe.ifBlank { EditTexts.ASK_DEFAULT }
    }

    /** Nothing to change (a read-only object, or nothing asked). */
    data class Noop(val replyHe: String) : EditResult() {
        override val messageHe: String get() = replyHe.ifBlank { EditTexts.NOOP }
    }

    /** The model refused. */
    data class Refused(val replyHe: String) : EditResult() {
        override val messageHe: String get() = replyHe.ifBlank { EditTexts.REFUSED }
    }

    /** The answer did not pass the phone's own validation (codes as rules.json errors). Nothing applied. */
    data class Invalid(val errors: List<DocError>, val replyHe: String = "") : EditResult() {
        override val messageHe: String get() = EditTexts.INVALID
    }

    data class Unreachable(val why: Unreach, val detail: String = "") : EditResult() {
        override val messageHe: String get() = why.messageHe
    }

    /** A non-200 answer, or a 200 whose body is not the expected JSON. */
    data class HttpError(val code: Int, val body: String, /** The server's own Hebrew reason, when it sent one. */ val he: String = "") : EditResult() {
        override val messageHe: String
            get() = if (he.isNotBlank()) EditClean.display(he) else when (code) {
                200 -> EditTexts.BAD_RESPONSE
                409 -> EditTexts.REV_MISMATCH
                else -> EditTexts.httpError(code)
            }
    }
}

/** GET /health. */
sealed class Health {
    data class Up(val dry: Boolean, val model: String) : Health()
    data class Down(val result: EditResult) : Health()
}

/**
 * One POST /edit. Only site metres and ids go out ([EditContext] has no lat/lon). [personal] is the phone's L3
 * layer: the harness uses it as the site's history instead of its own, so turns stay in step after the phone
 * rejects or undoes something. Each line goes out with batch_schema's keys only ([wireBatch]), so a field a pushed
 * file carries (a GPS fix, say) never leaves the phone. [batchId] names the new batch on both sides, so both mint
 * the same u: ids.
 *
 * [focusPoint] / [sendFocusPoint]: the phone's focus point of this turn (the point of the last turn's focus). When
 * sent, `context.focus_point` is that point or null, and context.py uses it instead of the one it derives from its
 * own turns; the two sides then always validate a `focus_point` ref the same way (after an undo, a reject, an app
 * restart, a cancelled request...).
 */
data class EditRequest(
    val site: String,
    val baseRev: Long,
    val say: String,
    val context: EditContext,
    val batchId: String,
    val personal: List<Map<String, Any?>> = emptyList(),
    val model: String? = null,
    val focusPoint: Pt? = null,
    val sendFocusPoint: Boolean = false,
    val photo: EditPhoto? = null,
) {
    fun json(): JMap {
        val ctx = context.requestJson()
        photo?.let { ctx["photo"] = if (it.fromGallery) "gallery" else "camera" }
        if (sendFocusPoint) ctx["focus_point"] = focusPoint?.let { arrayListOf<Any?>(DocOps.rnd(it.e), DocOps.rnd(it.n)) }
        val m = linkedMapOf<String, Any?>(
            "site" to site, "base_rev" to baseRev, "context" to ctx, "say" to say,
            "batch" to batchId, "personal" to ArrayList<Any?>(personal.map { wireBatch(it) }),
        )
        model?.let { m["model"] = it }
        photo?.let { m["photo"] = it.json() }
        return m
    }

    companion object {
        /** Keys that name a geographic position in any spelling: never sent, at any depth of an op. */
        private val GEO_KEY = Regex("(?i)(^|_)(lat|lon|lng|latitude|longitude|gps|wgs|ll)(_|$)|_ll$|^ll_")

        /**
         * A stored batch as it may leave the phone: batch_schema keys only, res entries with res keys only, and no
         * geographic key anywhere inside the ops (ops are kept as received, so only those keys are dropped there).
         */
        @Suppress("UNCHECKED_CAST")
        fun wireBatch(b: Map<String, Any?>): JMap {
            val out = linkedMapOf<String, Any?>()
            for (k in EditConst.BATCH_KEYS) if (b.containsKey(k)) out[k] = b[k]
            (out["ops"] as? List<*>)?.let { l -> out["ops"] = ArrayList<Any?>(l.map { dropGeo(it) }) }
            (out["res"] as? List<*>)?.let { l ->
                out["res"] = ArrayList<Any?>(l.map { r ->
                    if (r is Map<*, *>) linkedMapOf<String, Any?>().also { m -> for (k in EditConst.RES_KEYS) if (r.containsKey(k)) m[k] = r[k] } else r
                })
            }
            return out
        }

        private fun dropGeo(v: Any?): Any? = when (v) {
            is Map<*, *> -> linkedMapOf<String, Any?>().also { m ->
                for ((k, x) in v) if (!(k is String && GEO_KEY.containsMatchIn(k))) m[k.toString()] = dropGeo(x)
            }
            is List<*> -> ArrayList<Any?>(v.map { dropGeo(it) })
            else -> v
        }
    }
}

/**
 * HTTP client of the edit service (the PC harness for now: tools/ai/edit_harness.py serve). Blocking: call it off
 * the main thread. java.net.HttpURLConnection only, UTF-8 JSON both ways, connect timeout 3 s, read timeout 60 s,
 * and a total deadline per call ([EditConst.totalTimeoutMs]: a watchdog closes the connection), an answer of at most
 * [EditConst.MAX_ANSWER_BYTES]. A [Call] passed to [send] can be cancelled from another thread.
 *
 * The answer is never trusted: [validate] rebuilds the batch from the answer's ops with DocOps.batchFromResponse,
 * resolves and checks it with DocOps.propose against the phone's own base + personal layer, and uses the phone's
 * resolution (`res`), never the server's. Texts for the user are cleaned ([EditClean.display]).
 */
/**
 * How one HTTP exchange is made when it is not the client's own HttpURLConnection: the app passes one that goes
 * through its account (app.skiin.net.Api: token, base URL, account made on first use). Runs on the client's worker
 * thread inside the client's deadline; a cancelled or late call is abandoned, its answer dropped.
 */
fun interface EditTransport {
    fun exchange(method: String, path: String, body: String?, readMs: Int): EditClient.Raw
}

class EditClient(
    val baseUrl: String = EditConst.BASE_URL,
    private val connectTimeoutMs: Int = EditConst.CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = EditConst.READ_TIMEOUT_MS,
    private val totalTimeoutMs: Long = EditConst.totalTimeoutMs(connectTimeoutMs, readTimeoutMs),
    private val maxAnswerBytes: Int = EditConst.MAX_ANSWER_BYTES,
    /** null = this client's own HTTP to [baseUrl] (the PC harness); else every exchange goes through it. */
    private val transport: EditTransport? = null,
    /** "/edit" on the PC harness, "/v1/edit" on the Ski-In server. */
    val editPath: String = EditConst.EDIT_PATH,
    /** "/v1/edit/submit" on the Ski-In server; null where there is nothing to submit to (the harness). */
    val submitPath: String? = null,
) {
    /** A transport outcome: the answer JSON (HTTP 200), or the failure as an [EditResult]. */
    sealed class Raw {
        class Answer(val json: JMap) : Raw()
        class Failed(val result: EditResult) : Raw()
    }

    /**
     * One call in flight. [cancel] (any thread, no I/O on it) makes the waiting call return [EditResult.Cancelled] at
     * once; the waiting thread then closes the connection.
     */
    class Call {
        @Volatile var cancelled = false
            private set
        @Volatile internal var conn: HttpURLConnection? = null
        @Volatile internal var future: Future<*>? = null

        fun cancel() {
            cancelled = true
            future?.cancel(true)
        }

        internal fun abort() {
            conn?.let { c -> try { c.disconnect() } catch (_: Exception) { } }
        }
    }

    fun health(): Health = when (val r = call("GET", EditConst.HEALTH_PATH, null, Call(), minOf(readTimeoutMs, EditConst.HEALTH_TIMEOUT_MS))) {
        is Raw.Answer -> Health.Up(r.json["dry"] == true, r.json["model"] as? String ?: "")
        is Raw.Failed -> Health.Down(r.result)
    }

    /** POST /edit. */
    fun send(req: EditRequest, call: Call = Call()): Raw = call("POST", editPath, DocJson.stringify(req.json()), call, readTimeoutMs)

    /**
     * After "אישור": hands the accepted proposal to the server's review queue ([submitPath]) with its [weight] (2 = the
     * skier was at the place, 1 = not: spec 10, rule 18). null when this client has nowhere to submit.
     */
    fun submit(serverBatch: String, weight: Int, call: Call = Call(), reports: Map<String, Int> = emptyMap()): Raw? {
        val path = submitPath ?: return null
        val m = linkedMapOf<String, Any?>("batch" to serverBatch, "weight" to if (weight == 2) 2L else 1L)
        // each state report's own weight (spec 10 rule 18); 0 = the skier was not near that one
        if (reports.isNotEmpty()) m["reports"] = LinkedHashMap<String, Any?>().apply { for ((k, v) in reports) put(k, v.coerceIn(0, 2).toLong()) }
        val body = DocJson.stringify(m)
        return call("POST", path, body, call, readTimeoutMs)
    }

    /** [send] + [validate] in one go. */
    fun edit(req: EditRequest, ops: DocOps, base: Map<String, Any?>, ctx: DocCtx, clock: () -> Long = System::currentTimeMillis): EditResult =
        when (val r = send(req)) {
            is Raw.Failed -> r.result
            is Raw.Answer -> validate(r.json, req, ops, base, ctx, clock())
        }

    /**
     * One HTTP exchange on a worker thread; this thread waits at most the total deadline. When it passes (or [call]
     * is cancelled), the connection is closed, the worker stops at its next read, and this returns at once.
     */
    private fun call(method: String, path: String, body: String?, call: Call, readMs: Int): Raw {
        if (call.cancelled) return Raw.Failed(EditResult.Cancelled)
        val total = if (readMs == readTimeoutMs) totalTimeoutMs else EditConst.totalTimeoutMs(connectTimeoutMs, readMs)
        val stop = AtomicBoolean()
        val connected = AtomicBoolean()
        val f = try {
            WORKERS.submit<Raw> {
                val t = transport
                if (t == null) exchange(method, path, body, call, readMs, stop, connected)
                else { connected.set(true); t.exchange(method, path, body, readMs) }
            }
        } catch (e: Exception) {
            return Raw.Failed(failure(e, false))
        }
        call.future = f
        if (call.cancelled) f.cancel(true)
        return try {
            f.get(total, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            stop.set(true)
            call.abort()
            f.cancel(true)
            Raw.Failed(if (call.cancelled) EditResult.Cancelled
                else EditResult.Unreachable(if (connected.get()) Unreach.TIMEOUT else Unreach.NO_SERVER, "no answer within $total ms"))
        } catch (_: CancellationException) {
            stop.set(true)
            call.abort()
            Raw.Failed(EditResult.Cancelled)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            stop.set(true)
            call.abort()
            f.cancel(true)
            Raw.Failed(EditResult.Cancelled)
        } catch (e: ExecutionException) {
            Raw.Failed(failure((e.cause as? Exception) ?: e, connected.get()))
        } finally {
            call.future = null
        }
    }

    private fun exchange(method: String, path: String, body: String?, call: Call, readMs: Int, stop: AtomicBoolean, connected: AtomicBoolean): Raw {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            call.conn = conn
            if (call.cancelled || stop.get()) return Raw.Failed(EditResult.Cancelled)
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readMs
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.connect()
                connected.set(true)
                conn.outputStream.use { it.write(bytes) }
            } else {
                conn.connect()
                connected.set(true)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            if (conn.contentLengthLong > maxAnswerBytes) return Raw.Failed(EditResult.HttpError(code, TOO_BIG))
            val text = read(stream, maxAnswerBytes, stop) ?: return Raw.Failed(EditResult.HttpError(code, TOO_BIG))
            if (code != 200) return Raw.Failed(EditResult.HttpError(code, text.take(ERROR_BODY_MAX)))
            val json = try { DocJson.parseObj(text) } catch (_: Exception) { null }
            if (json == null) Raw.Failed(EditResult.HttpError(code, text.take(ERROR_BODY_MAX))) else Raw.Answer(json)
        } catch (e: Exception) {
            Raw.Failed(if (call.cancelled) EditResult.Cancelled else failure(e, connected.get()))
        } finally {
            call.conn = null
            try { conn?.disconnect() } catch (_: Exception) { }
        }
    }

    /** At most [max] bytes as UTF-8 text, or null when the body is bigger (the rest is not read). Stops on [stop]. */
    private fun read(s: InputStream?, max: Int, stop: AtomicBoolean): String? {
        if (s == null) return ""
        s.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                if (stop.get()) throw SocketTimeoutException("deadline passed while reading")
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > max) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
    }

    companion object {
        private const val TOO_BIG = "the answer is too big"
        private const val ERROR_BODY_MAX = 2_000
        private const val ID_MAX = 120

        /** The threads that do the blocking HTTP work (daemons; idle ones end after a minute). */
        private val WORKERS = ThreadPoolExecutor(0, 8, 60, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Thread(r, "edit-http").apply { isDaemon = true }
        }

        /**
         * A transport exception -> why the service could not be reached. Android without the INTERNET permission
         * fails socket() with EACCES ("Permission denied", older kernels) or, through the eBPF cgroup hook of newer
         * ones, EPERM ("Operation not permitted"); some builds throw SecurityException.
         */
        fun failure(e: Exception, connected: Boolean): EditResult.Unreachable {
            val msg = e.toString()
            val why = when {
                e is SecurityException -> Unreach.NO_PERMISSION
                e is UnknownServiceException -> if (msg.contains("CLEARTEXT", ignoreCase = true)) Unreach.CLEARTEXT_BLOCKED else Unreach.NO_SERVER
                e is SocketTimeoutException -> if (connected) Unreach.TIMEOUT else Unreach.NO_SERVER
                msg.contains("EACCES") || msg.contains("EPERM") || msg.contains("Permission denied", ignoreCase = true) ||
                    msg.contains("Operation not permitted", ignoreCase = true) -> Unreach.NO_PERMISSION
                e is ConnectException -> Unreach.NO_SERVER
                else -> Unreach.NO_SERVER
            }
            return EditResult.Unreachable(why, msg)
        }

        /**
         * The server's answer -> an [EditResult], validated on the phone against [base] + [personal] (the layer as it
         * is now; the crowd layer is empty for now) with [ctx] (EditContext.docCtx).
         */
        @Suppress("UNCHECKED_CAST")
        fun validate(
            answer: Map<String, Any?>, req: EditRequest, ops: DocOps, base: Map<String, Any?>, ctx: DocCtx, nowMs: Long,
            personal: List<Map<String, Any?>> = req.personal,
        ): EditResult {
            val rawReply = answer["reply_he"] as? String ?: ""
            val reply = EditClean.display(rawReply)              // what the user sees
            val model = EditClean.display(answer["model"] as? String ?: "", 64)
            when (answer["kind"]) {
                "ask" -> {
                    val ask = answer["ask"] as? Map<String, Any?>
                    val opts = (ask?.get("options") as? List<*>)?.filterIsInstance<String>()
                        ?.filter { it.isNotEmpty() && it.length <= ID_MAX }?.distinct()?.take(EditConst.ASK_OPTIONS_MAX) ?: emptyList()
                    return EditResult.Ask(EditClean.display(ask?.get("question_he") as? String), opts, reply)
                }
                "noop" -> return EditResult.Noop(reply)
                "refused" -> return EditResult.Refused(reply)
                "applied" -> Unit
                else -> return EditResult.Invalid(listOf(DocError("SCHEMA", null, "unknown answer kind ${EditClean.display(answer["kind"]?.toString(), 40)}")), reply)
            }
            val sent = answer["batch"] as? Map<String, Any?>
                ?: return EditResult.Invalid(listOf(DocError("SCHEMA", null, "applied without a batch")), reply)
            val baseRev = (base["rev"] as? Number)?.toLong() ?: 1L
            // an answer made for another site or doc rev (late, misrouted): the phone would rebuild its own envelope,
            // but the ids and refs of the model's ops were chosen on another doc
            (sent["site"] as? String)?.let { if (it != req.site) return EditResult.Invalid(listOf(DocError("BATCH", null, "the answer is for site $it")), reply) }
            (sent["base_rev"] as? Number)?.let { if (it.toLong() != baseRev) return EditResult.Invalid(listOf(DocError("BATCH", null, "the answer is for doc rev $it")), reply) }
            val focusRaw = (answer["focus"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            // only the model's own words go through: the ops as it gave them, never the server's res
            val resp = linkedMapOf<String, Any?>("ops" to DocJson.deepCopy(sent["ops"]), "reply_he" to rawReply, "ask" to null,
                "focus" to ArrayList<Any?>(focusRaw))
            val meta = linkedMapOf<String, Any?>("device" to EditConst.DEVICE, "seq" to (personal.size + 1).toLong(), "t" to nowMs,
                "via" to "ai:" + model.ifEmpty { "?" }, "req" to EditClean.cut(req.say, EditConst.REQ_MAX))
            val (raw, errs) = ops.batchFromResponse(resp, req.site, baseRev, req.batchId, meta)
            if (errs.isNotEmpty()) return EditResult.Invalid(errs, reply)
            if (raw == null) return EditResult.Ask(EditTexts.ASK_DEFAULT, emptyList(), reply)
            if ((raw["ops"] as? List<*>).isNullOrEmpty()) return EditResult.Noop(reply)
            val p = ops.propose(base, emptyList(), personal, raw, ctx)
            if (!p.ok) return EditResult.Invalid(p.errors, reply)
            val batch = p.batch!!
            val tmp2u = HashMap<String, String>()
            val opl = batch["ops"] as List<*>
            val res = batch["res"] as List<*>
            for (i in opl.indices) {
                val t = (opl[i] as? Map<*, *>)?.get("tmp") as? String ?: continue
                val u = (res.getOrNull(i) as? Map<*, *>)?.get("u") as? String ?: continue
                tmp2u[t] = u
            }
            // tmp names -> the u: ids the phone minted; ids that are not in the new doc point at nothing and are dropped
            val effObjs = DocOps.objects(p.effective!!)
            val focus = focusRaw.map { tmp2u[it] ?: it }.filter { it in effObjs }.distinct()
            val diff = p.diff!!
            val summary = EditSummary.lines(ops, p.prev, p.effective!!, diff, batch)
            return EditResult.Applied(EditProposal(req.say, reply, raw, batch, diff, summary, focus, p.orphans, model, p, ctx,
                serverBatch = ((answer["batch"] as? Map<*, *>)?.get("batch") as? String)?.take(ID_MAX)))
        }
    }
}
