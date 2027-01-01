package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.Pt
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.hypot

/**
 * A proposal this phone handed to the server's review queue and that is not decided yet (spec 11, "דבר אל המפה":
 * "בטלפון: ההצעות שלי ומצבן, הסימונים המקווקווים שלי"). It never leaves the phone: the server already has the
 * proposal itself, this only remembers which batch of the personal layer it was.
 *
 * [batch] = the id of the batch in the personal layer; [proposal] = the server's id of the proposal ("" when it gave
 * none); [sentMs] = when the server took it; [skip] = objects of the batch that were state reports ("סגור עכשיו"):
 * answers, not part of the proposal (spec 10, rule 21), so they get no mark.
 */
data class SentProposal(val batch: String, val proposal: String, val sentMs: Long, val skip: List<String> = emptyList())

/** Spec 10, rule 21: the proposer alone sees the proposal dashed, with "ממתין לאישור", for up to 30 days. */
object PendingRules {
    /** True while the dashed mark of [p] is shown: from the moment it was sent until [EditConst.PENDING_SHOWN_MS] later. */
    fun shown(p: SentProposal, nowMs: Long): Boolean = nowMs - p.sentMs <= EditConst.PENDING_SHOWN_MS
}

/**
 * The proposals of one site that wait for a decision, as JSON lines in [file] (next to the personal layer). Only
 * waiting ones are kept: a decided proposal ([decided]) and one older than 30 days ([live]) leave the file, so it
 * holds nothing the marks do not need. A line that cannot be read is dropped at the next write.
 *
 * Every method reads the file again (it is a few lines), so a change made through another instance is seen at the
 * next call; one lock for the process keeps two writers apart.
 */
class PendingStore(val file: File) {

    /** Every proposal in the file, oldest first. Never throws: an unreadable file is an empty list. */
    fun list(): List<SentProposal> = synchronized(LOCK) { read() }

    /** The proposals still shown at [nowMs]; the others are taken out of the file. */
    fun live(nowMs: Long): List<SentProposal> = synchronized(LOCK) {
        val all = read()
        val keep = all.filter { PendingRules.shown(it, nowMs) }
        if (keep.size != all.size) try { write(keep) } catch (_: IOException) { /* they stay hidden; dropped at the next write */ }
        keep
    }

    /** Remembers [p] (in place of an older line of the same batch). Throws IOException when the file cannot be written. */
    fun add(p: SentProposal): Unit = synchronized(LOCK) {
        write(read().filter { it.batch != p.batch } + p)
    }

    /**
     * The server decided the proposal [proposal] (approved or rejected: either way the dashed mark goes, spec 11).
     * True when it was waiting here.
     */
    fun decided(proposal: String): Boolean = synchronized(LOCK) {
        if (proposal.isEmpty()) return@synchronized false
        val all = read()
        val keep = all.filter { it.proposal != proposal }
        if (keep.size == all.size) return@synchronized false
        write(keep)
        true
    }

    private fun read(): List<SentProposal> {
        val text = try { if (file.isFile) file.readText(Charsets.UTF_8) else "" } catch (_: IOException) { "" }
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<SentProposal>()
        for (raw in text.split('\n')) {
            if (raw.isBlank()) continue
            val m = try { DocJson.parse(raw) as? Map<*, *> } catch (_: Exception) { null } ?: continue
            val batch = m["batch"] as? String ?: continue
            val t = (m["t"] as? Number)?.toLong() ?: continue
            if (batch.isEmpty()) continue
            out.add(SentProposal(batch, m["proposal"] as? String ?: "", t, (m["skip"] as? List<*>).orEmpty().filterIsInstance<String>()))
        }
        return out
    }

    private fun write(all: List<SentProposal>) {
        if (all.isEmpty()) {
            if (file.exists() && !file.delete()) throw IOException("cannot delete ${file.name}")
            return
        }
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.absolutePath + ".tmp")
        val text = all.joinToString("") { p ->
            DocJson.stringify(linkedMapOf<String, Any?>("batch" to p.batch, "proposal" to p.proposal, "t" to p.sentMs, "skip" to ArrayList<Any?>(p.skip))) + "\n"
        }
        try {
            tmp.writeText(text, Charsets.UTF_8)
            // whole file or nothing, as the personal layer is written
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    private companion object {
        val LOCK = Any()
    }
}

/**
 * One object of a waiting proposal, as the map marks it: [lines] (site metres) are drawn dashed for a run or a lift,
 * [point] gets a dashed ring for a place, and the tag "ממתין לאישור" stands at [tag].
 */
class PendingMark(val batch: String, val id: String, val lines: List<List<Pt>>, val point: Pt?, val tag: Pt)

object PendingMarks {
    /**
     * The marks of the proposals in [sent] that are shown at [nowMs], on the doc the user sees ([effective] = base +
     * the personal layer [layer], of which the fold applied the batches [applied]).
     *
     * A proposal is marked only while its batch is part of that doc: one the user undid, or that the fold refuses on
     * a newer map, changes nothing on the map, so there is nothing to mark. The marked objects are the ones the
     * batch resolved to (`res[i].id`, or `res[i].u` for an object it added), without the state reports of
     * [SentProposal.skip]. An object the proposal deletes is still in the doc (flagged deleted), so its line is
     * marked where it was.
     */
    fun of(
        ops: DocOps, effective: Map<String, Any?>, layer: List<Map<String, Any?>>, applied: Collection<Any?>,
        sent: List<SentProposal>, nowMs: Long,
    ): List<PendingMark> {
        val objs = effective["objects"] as? Map<*, *> ?: return emptyList()
        val out = ArrayList<PendingMark>()
        for (p in sent) {
            if (!PendingRules.shown(p, nowMs)) continue
            if (applied.none { it == p.batch }) continue
            val b = layer.firstOrNull { it["batch"] == p.batch } ?: continue
            val skip = p.skip.map { it.lowercase() }.toSet()
            val ids = LinkedHashSet<String>()
            for (r in (b["res"] as? List<*>).orEmpty()) {
                val m = r as? Map<*, *> ?: continue
                val id = (m["id"] as? String ?: m["u"] as? String) ?: continue
                if (id.lowercase() !in skip) ids.add(id)
            }
            for (id in ids) {
                @Suppress("UNCHECKED_CAST")
                val o = (objs[id] ?: objs[id.lowercase()]) as? Map<String, Any?> ?: continue
                mark(ops, p.batch, id, o)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun mark(ops: DocOps, batch: String, id: String, o: Map<String, Any?>): PendingMark? = try {
        when (o["kind"]) {
            "lift" -> lineMark(batch, id, listOf(ops.liftChain(o)))
            "run", "seg" -> lineMark(batch, id, ops.runPolys(o))
            else -> point(o["at"])?.let { PendingMark(batch, id, emptyList(), it, it) }
        }
    } catch (_: Exception) {
        null                                                   // an object this build cannot read gets no mark
    }

    private fun lineMark(batch: String, id: String, polys: List<List<Pt>>): PendingMark? {
        val lines = polys.filter { l -> l.size >= 2 && l.all { it.e.isFinite() && it.n.isFinite() } }
        val longest = lines.maxByOrNull { length(it) } ?: return null
        return PendingMark(batch, id, lines, null, middle(longest))
    }

    private fun point(v: Any?): Pt? {
        val l = v as? List<*> ?: return null
        val e = (l.getOrNull(0) as? Number)?.toDouble() ?: return null
        val n = (l.getOrNull(1) as? Number)?.toDouble() ?: return null
        return if (e.isFinite() && n.isFinite()) Pt(e, n) else null
    }

    private fun length(l: List<Pt>): Double {
        var s = 0.0
        for (i in 0 until l.size - 1) s += hypot(l[i + 1].e - l[i].e, l[i + 1].n - l[i].n)
        return s
    }

    /** The point half way along [l]: where the tag of a line stands. */
    fun middle(l: List<Pt>): Pt {
        val goal = length(l) / 2
        var s = 0.0
        for (i in 0 until l.size - 1) {
            val d = hypot(l[i + 1].e - l[i].e, l[i + 1].n - l[i].n)
            if (d > 0 && s + d >= goal) {
                val f = (goal - s) / d
                return Pt(l[i].e + (l[i + 1].e - l[i].e) * f, l[i].n + (l[i + 1].n - l[i].n) * f)
            }
            s += d
        }
        return l.last()
    }
}
