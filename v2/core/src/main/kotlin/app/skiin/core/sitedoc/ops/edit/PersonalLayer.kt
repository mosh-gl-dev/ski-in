package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.FoldReport
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Proposal
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** A line of the personal file that could not be used: 1-based [line], why, and the start of its text. */
data class BrokenLine(val line: Int, val reason: String, val text: String)

/**
 * The L3 personal layer of one site (docs/MAPDOC-PLAN.md): the batches this phone accepted, in device order, as JSON
 * lines in [file], one resolved batch (batch_schema.json, with `res`) per line.
 *
 * - **Append only**, with one exception: a state report ("סגור עכשיו") is for its day only, so [drop] takes such
 *   batches (and the reverts of them) out of the file once the day is over (EditSession). Undo never deletes a line: it appends a revert batch (`{"op": "revert", "batch": <id>}`, alone
 *   in its batch). ops.py / DocOps define revert `prev` as the latest earlier batch of the layer that is neither
 *   reverted nor itself a revert, so undo, undo walks back; a revert cannot be reverted (v1), so there is no redo.
 * - **Atomic.** Every write puts the whole file in `<name>.tmp` and renames it over the file
 *   (Files.move ATOMIC_MOVE; API 26+ on Android), so a crash leaves the old file or the new one, never half a line.
 * - **Corrupt-line tolerant.** A line that is not a JSON object with a string `batch` and a list `ops`, or that is
 *   for another site, is skipped and reported in [broken]; the rest still folds. Broken lines are kept verbatim when
 *   the file is rewritten (nothing the user made is thrown away).
 * - **Changes by content.** The file is read again when its bytes change (SHA-1), not its time: `adb push` keeps
 *   the PC's mtime.
 * - **Other base revs.** Batches keep the `base_rev` they were made on. A fold over a newer doc still replays them;
 *   an op whose target is gone becomes an orphan in the [FoldReport] (DocOps.fold), the rest applies.
 *
 * Thread safety: every public method holds one lock per FILE (by canonical path), shared by every PersonalLayer
 * on that file in this process: two instances on one file (an old session finishing an accept while the screen
 * builds a new one) never lose an append or collide on the tmp file. (One app process writes the file; a push from
 * the PC is atomic on the device side and is read again by content.)
 */
class PersonalLayer(val file: File, val site: String) {

    private val lock: Any = lockFor(file)

    private var hash: String? = null
    private var lines: List<String> = emptyList()
    private var batchesCache: List<JMap> = emptyList()
    private var brokenCache: List<BrokenLine> = emptyList()

    /** The usable batches, in file order (deep copies are not made: do not change them). */
    fun batches(): List<JMap> = synchronized(lock) {
        reloadIfChanged()
        batchesCache
    }

    /** The lines skipped at the last read. */
    fun broken(): List<BrokenLine> = synchronized(lock) {
        reloadIfChanged()
        brokenCache
    }

    /** SHA-1 of the file bytes ("" when there is no file): changes whenever the content does. */
    fun contentHash(): String = synchronized(lock) {
        reloadIfChanged()
        hash ?: ""
    }

    /** Reads the file again if its content changed since the last read. True when it did. */
    fun reloadIfChanged(): Boolean = synchronized(lock) { reload() }

    private fun reload(): Boolean {
        val bytes = if (file.isFile) file.readBytes() else null
        val h = bytes?.let { sha1(it) } ?: ""
        if (h == hash) return false
        hash = h
        val text = bytes?.toString(Charsets.UTF_8) ?: ""
        val ls = if (text.isEmpty()) emptyList() else text.split('\n').map { it.removeSuffix("\r") }
        lines = ls.filter { it.isNotBlank() }
        val ok = ArrayList<JMap>()
        val bad = ArrayList<BrokenLine>()
        ls.forEachIndexed { i, raw ->
            if (raw.isBlank()) return@forEachIndexed
            val why = try {
                val m = DocJson.parse(raw)
                when {
                    m !is Map<*, *> -> "not a JSON object"
                    m["batch"] !is String || (m["batch"] as String).isEmpty() -> "no batch id"
                    m["ops"] !is List<*> -> "no ops list"
                    m["site"] != null && m["site"] != site -> "batch of site ${m["site"]}"
                    else -> {
                        @Suppress("UNCHECKED_CAST")
                        ok.add(m as JMap)
                        null
                    }
                }
            } catch (e: Exception) {
                "not JSON: ${e.message?.take(80)}"
            }
            if (why != null) bad.add(BrokenLine(i + 1, why, raw.take(120)))
        }
        batchesCache = ok
        brokenCache = bad
        return true
    }

    /**
     * Rewrites the file without the batches [ids] and the revert-only batches that name one of them (atomically).
     * Broken lines stay. Returns how many lines went. Throws IOException when the file cannot be written.
     */
    fun drop(ids: Set<String>): Int = synchronized(lock) {
        reload()
        if (ids.isEmpty()) return@synchronized 0
        val keep = lines.filterNot { raw ->
            val m = try { DocJson.parse(raw) as? Map<*, *> } catch (_: Exception) { null } ?: return@filterNot false
            if (m["batch"] in ids) return@filterNot true
            val ops = m["ops"] as? List<*> ?: return@filterNot false
            ops.isNotEmpty() && ops.all { o -> (o as? Map<*, *>)?.let { (it["op"] as? String)?.lowercase() == "revert" && it["batch"] in ids } == true }
        }
        val gone = lines.size - keep.size
        if (gone > 0) { writeLines(keep); reload() }
        gone
    }

    /** Appends one resolved batch (atomically). Throws IOException when the file cannot be written. */
    fun append(batch: Map<String, Any?>): Unit = synchronized(lock) {
        reload()
        require(batch["batch"] is String) { "a batch needs a string id" }
        require(batchesCache.none { it["batch"] == batch["batch"] }) { "batch id ${batch["batch"]} is used already" }
        writeLines(lines + DocJson.stringify(batch))
    }

    /**
     * Undo the last edit the user can see: the latest batch that the fold over [base] APPLIED (not one it refused,
     * e.g. made on an older doc rev that no longer takes it), that is not reverted and not itself a revert, and
     * whose revert changes the doc. `{"op": "revert", "batch": <that id>}` is proposed as a new batch [batchId]
     * (crowd layer empty for now) and appended when it validates. Returns null when there is nothing visible to
     * undo, else the proposal (ok = appended; not ok = no candidate validated, its errors).
     */
    fun undoLast(ops: DocOps, base: Map<String, Any?>, ctx: DocCtx, batchId: String, meta: Map<String, Any?> = emptyMap()): Proposal? = synchronized(lock) {
        val layer = batches()
        val applied = ops.fold(base, emptyList(), layer, ctx).second.applied
        var failed: Proposal? = null
        for (cand in layer.asReversed()) {
            val target = cand["batch"] as? String ?: continue
            if (ops.isRevertOnly(cand) || applied.none { DocJson.eq(it, target) }) continue
            val b = linkedMapOf<String, Any?>(
                "v" to 1L, "batch" to batchId, "site" to site, "base_rev" to ((base["rev"] as? Number)?.toLong() ?: 1L),
            )
            for (k in listOf("device", "seq", "t", "via", "req", "because")) if (meta[k] != null) b[k] = meta[k]
            b["ops"] = arrayListOf<Any?>(linkedMapOf<String, Any?>("op" to "revert", "batch" to target, "because" to "undo"))
            val p = ops.propose(base, emptyList(), layer, b, ctx)
            if (!p.ok) { if (failed == null) failed = p; continue }
            if (p.diff!!.values.all { it.isEmpty() }) continue   // reverting it would change nothing the user sees
            append(p.batch!!)
            return@synchronized p
        }
        failed
    }

    /** base + the personal layer (crowd empty for now). The report holds rejected batches and orphans. */
    fun fold(ops: DocOps, base: Map<String, Any?>, ctx: DocCtx): Pair<JMap, FoldReport> = synchronized(lock) {
        ops.fold(base, emptyList(), batches(), ctx)
    }

    private fun writeLines(out: List<String>) {
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absolutePath + ".tmp")
        val bytes = out.joinToString("") { it + "\n" }.toByteArray(Charsets.UTF_8)
        java.io.FileOutputStream(tmp).use { s ->
            s.write(bytes)
            s.flush()
            s.fd.sync()
        }
        var tries = 0
        while (true) {
            try {
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                break
            } catch (e: java.nio.file.AccessDeniedException) {
                // Windows (the PC tests): a scanner or indexer can hold the just-written file for a moment
                if (++tries >= MOVE_TRIES) { tmp.delete(); throw e }
                Thread.sleep(15L * tries)
            } catch (e: IOException) {
                tmp.delete()
                throw e
            }
        }
        hash = null                                            // read back what is on disk now
        reload()
    }

    private fun sha1(b: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MOVE_TRIES = 8
        private val LOCKS = java.util.concurrent.ConcurrentHashMap<String, Any>()

        /** One lock object per file of this process (canonical path; the absolute one when that cannot be read). */
        private fun lockFor(f: File): Any {
            val key = try { f.canonicalPath } catch (_: IOException) { f.absolutePath }
            return LOCKS.computeIfAbsent(key) { Any() }
        }
    }
}
