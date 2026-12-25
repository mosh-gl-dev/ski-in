package app.skiin.core.sitedoc.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.hypot

/**
 * Runs every tools/sitedoc/golden/\*.json case through DocOps with the same checks as tools/sitedoc/test_ops.py
 * (codes, change classes, object props/geometry, res, orphans, reverted, invariants and the py checks).
 */
@Suppress("UNCHECKED_CAST")
class GoldenTest {

    companion object {
        val rules get() = Fixtures.rules
        val ops get() = Fixtures.ops
        fun baseDoc(site: String): JMap = Fixtures.baseDoc(site)
        fun heightsOf(site: String): DocHeights? = Fixtures.heightsOf(site)
    }

    private class Out(
        val ok: Boolean, val errors: List<DocError>, val ask: Boolean = false,
        val prev: JMap? = null, val effective: JMap? = null, val diff: Map<String, List<String>>? = null,
        val report: FoldReport? = null, val batch: JMap? = null, val incrementalEqual: Boolean? = null,
        val input: Map<String, Any?>? = null, val base: JMap? = null, val ctx: DocCtx? = null, val baseHashes: Pair<String, String>? = null,
    )

    private fun makeBase(c: Map<String, Any?>): JMap {
        val base = DocJson.deepCopy(baseDoc(c["site"] as String))
        val p = c["doc_patch"] as? Map<String, Any?> ?: emptyMap()
        if (p.containsKey("rev")) base["rev"] = p["rev"]
        val objs = DocOps.objects(base)
        for (i in (p["gone"] as? List<*>) ?: emptyList<Any?>()) (objs[i as String] as JMap)["gone"] = true
        for (i in (p["unstable"] as? List<*>) ?: emptyList<Any?>()) (objs[i as String] as JMap)["unstable"] = true
        return base
    }

    private fun ctxOf(c: Map<String, Any?>) = DocCtx.from(c["ctx"] as? Map<String, Any?>, rules, heightsOf(c["site"] as String))
    private fun list(v: Any?): List<Map<String, Any?>> = ((v as? List<*>) ?: emptyList<Any?>()).map { it as Map<String, Any?> }

    private fun runCase(c: Map<String, Any?>): Out {
        val base = makeBase(c)
        val ctx = ctxOf(c)
        val crowd = list(c["crowd"])
        val hist = list(c["history"])
        val h0 = ops.objHash(base)
        var batch = c["batch"] as Map<String, Any?>?
        if (c.containsKey("response")) {
            val m = LinkedHashMap((c["batch_meta"] as? Map<String, Any?>) ?: emptyMap())
            val baseRev = (m.remove("base_rev") as? Number)?.toLong() ?: 1L
            val bid = m.remove("batch") as? String ?: "resp"
            val (b, errs) = ops.batchFromResponse(c["response"] as Map<String, Any?>, c["site"] as String, baseRev, bid, m)
            if (errs.isNotEmpty()) return Out(false, errs)
            if (b == null) {
                val (prev, rep) = ops.fold(base, crowd, hist, ctx)
                return Out(true, emptyList(), ask = true, prev = prev, effective = prev, diff = ops.diff(prev, prev), report = rep,
                    baseHashes = h0 to ops.objHash(base))
            }
            batch = b
        }
        if (batch == null) {
            val (empty, _) = ops.fold(base, crowd, emptyList(), ctx)
            val (eff, rep) = ops.fold(base, crowd, hist, ctx)
            return Out(true, emptyList(), prev = empty, effective = eff, diff = ops.diff(empty, eff), report = rep, baseHashes = h0 to ops.objHash(base))
        }
        val p = ops.propose(base, crowd, hist, batch, ctx)
        return Out(p.ok, p.errors, prev = p.prev, effective = p.effective, diff = p.diff, report = p.report, batch = p.batch,
            incrementalEqual = p.incrementalEqual, input = batch, base = base, ctx = ctx, baseHashes = h0 to ops.objHash(base))
    }

    private fun tmpIds(out: Out): Map<String, String> {
        val b = out.batch ?: return emptyMap()
        val m = HashMap<String, String>()
        val res = (b["res"] as? List<*>) ?: emptyList<Any?>()
        (b["ops"] as List<*>).forEachIndexed { i, op ->
            val r = res.getOrNull(i) as? Map<String, Any?>
            val u = r?.get("u") as? String
            if (u != null) {
                val o = ops.normOp(op as Map<String, Any?>)
                m[(o["tmp"] as? String) ?: "${o["op"]}$i"] = u
            }
        }
        return m
    }

    private fun realId(out: Out, k: String) = if (k.startsWith("tmp:")) tmpIds(out)[k.substring(4)] ?: k else k
    private fun lookup(out: Out, st: JMap?, k: String): JMap? = st?.let { DocOps.objects(it)[realId(out, k)] as JMap? }

    private fun getPath(o: Any?, path: String): Any? {
        var cur = o
        for (part in path.split('.')) {
            cur = when (cur) {
                is List<*> -> part.toIntOrNull()?.let { i -> val j = if (i < 0) cur.size + i else i; cur.getOrNull(j) ?: return "#absent" } ?: return "#absent"
                is Map<*, *> -> if (cur.containsKey(part)) cur[part] else return "#absent"
                else -> return "#absent"
            }
        }
        return cur
    }

    /** Python == with numbers within 0.01 (metres). */
    private fun near(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> Math.abs(a.toDouble() - b.toDouble()) <= 0.01
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { near(a[it], b[it]) }
        a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.all { (k, v) -> b.containsKey(k) && near(v, b[k]) }
        else -> a == b
    }

    private fun check(c: Map<String, Any?>, out: Out): List<String> {
        val e = c["expect"] as Map<String, Any?>
        val bad = ArrayList<String>()
        if (out.ok != e["ok"]) return listOf("ok ${out.ok}, expected ${e["ok"]}; errors ${out.errors}")
        if (!out.ok) {
            val codes = out.errors.map { it.code }
            if (codes != e["errors"]) bad.add("errors $codes, expected ${e["errors"]} (${out.errors})")
            return bad
        }
        if (out.ask != DocJson.truthy(e["ask"])) bad.add("ask ${out.ask}, expected ${e["ask"]}")
        val want = ((e["diff"] as? Map<String, Any?>) ?: emptyMap()).mapValues { (it.value as List<*>).map { i -> realId(out, i as String) }.sorted() }
        for (k in DocOps.CLASSES) {
            val got = out.diff!![k] ?: emptyList()
            if (got != (want[k] ?: emptyList<String>())) bad.add("diff $k $got, expected ${want[k] ?: emptyList<String>()}")
        }
        for ((k, paths) in (e["objects"] as? Map<String, Any?>) ?: emptyMap()) {
            val o = lookup(out, out.effective, k)
            if (paths == "#absent") { if (o != null) bad.add("$k should be absent"); continue }
            if (o == null) { bad.add("$k missing"); continue }
            for ((p, v) in paths as Map<String, Any?>) {
                val got = getPath(o, p)
                if (!near(got, v)) bad.add("$k.$p = $got, expected $v")
            }
        }
        val tol = (e["tol_m"] as? Number)?.toDouble() ?: 0.0
        for ((k, v) in (e["at_m"] as? Map<String, Any?>) ?: emptyMap()) {
            val o = lookup(out, out.effective, k)
            val at = o?.get("at") as? List<*>
            val w = v as List<*>
            if (at == null) bad.add("$k has no at")
            else if (hypot((at[0] as Number).toDouble() - (w[0] as Number).toDouble(), (at[1] as Number).toDouble() - (w[1] as Number).toDouble()) > tol + 1e-9)
                bad.add("$k at $at, expected $w (tol $tol)")
        }
        if (e.containsKey("res")) {
            val res = (out.batch?.get("res") as? List<*>) ?: emptyList<Any?>()
            (e["res"] as List<*>).forEachIndexed { i, wr ->
                val got = res.getOrNull(i) as? Map<String, Any?>
                if (wr == null) { if (got != null) bad.add("res[$i] $got, expected null"); return@forEachIndexed }
                for ((kk, vv) in wr as Map<String, Any?>) if (!near(got?.get(kk), vv)) bad.add("res[$i].$kk = ${got?.get(kk)}, expected $vv")
            }
        }
        val rep = out.report ?: FoldReport()
        if (e.containsKey("orphans") || rep.orphans.isNotEmpty()) {
            val got = rep.orphans.map { "${it.batch}/${it.op}" }.sorted()
            val exp = list(e["orphans"]).map { "${it["batch"]}/${(it["op"] as Number).toInt()}" }.sorted()
            if (got != exp) bad.add("orphans $got, expected $exp")
        }
        if (e.containsKey("reverted") && rep.reverted.map { it.toString() }.sorted() != (e["reverted"] as List<*>).map { it.toString() }.sorted())
            bad.add("reverted ${rep.reverted}, expected ${e["reverted"]}")
        if (rep.rejected.isNotEmpty()) bad.add("stored batches rejected: ${rep.rejected}")
        // invariants
        out.baseHashes?.let { (h0, h1) -> if (h0 != h1) bad.add("the base doc was modified") }
        if (out.incrementalEqual == false) bad.add("applying the batch on the previous state differs from folding the whole log")
        if (out.batch != null) {
            val se = ops.schemaErrors(out.batch, ops.batchSchema)
            if (se.isNotEmpty()) bad.add("resolved batch breaks the envelope schema: $se")
            val again = ops.propose(out.base!!, list(c["crowd"]), list(c["history"]), out.input!!, out.ctx!!)
            if (ops.objHash(again.effective) != ops.objHash(out.effective) || !DocJson.eq(again.batch, out.batch))
                bad.add("resolving the batch twice gives different results")
        }
        if (out.effective != null) {
            val (eff2, _) = ops.fold(makeBase(c), list(c["crowd"]), list(c["history"]) + listOfNotNull(out.batch), ctxOf(c))
            if (ops.objHash(eff2) != ops.objHash(out.effective)) bad.add("fold is not deterministic")
        }
        bad += pyChecks(c, out)
        return bad
    }

    private fun pyChecks(c: Map<String, Any?>, out: Out): List<String> {
        val bad = ArrayList<String>()
        val py = (c["expect"] as Map<String, Any?>)["py"] as? Map<String, Any?> ?: return bad
        val h = heightsOf(c["site"] as String) ?: return listOf("py checks need heights")
        (py["near_line"] as? Map<String, Any?>)?.let { q ->
            val o = lookup(out, out.effective, q["obj"] as String) ?: return listOf("near_line: no ${q["obj"]}")
            val line = DocOps.objects(out.effective!!)[q["line"] as String] as JMap
            val pl = ops.liftOriented(line, h)
            val at = o["at"] as List<*>
            val p = Pt((at[0] as Number).toDouble(), (at[1] as Number).toDouble())
            val nq = ops.nearestOn(pl, p)
            val d = hypot(nq.e - p.e, nq.n - p.n)
            var best = -1.0
            var acc = 0.0
            var frac = 0.0
            var total = 0.0
            for (i in 0 until pl.size - 1) total += hypot(pl[i + 1].e - pl[i].e, pl[i + 1].n - pl[i].n)
            for (i in 0 until pl.size - 1) {
                val a = pl[i]
                val b = pl[i + 1]
                val s = hypot(b.e - a.e, b.n - a.n)
                val f = if (s == 0.0) 0.0 else minOf(maxOf(((p.e - a.e) * (b.e - a.e) + (p.n - a.n) * (b.n - a.n)) / (s * s), 0.0), 1.0)
                val qd = hypot(a.e + f * (b.e - a.e) - p.e, a.n + f * (b.n - a.n) - p.n)
                if (best < 0 || qd < best) { best = qd; frac = (acc + f * s) / total }
                acc += s
            }
            if (d > (q["tol_m"] as Number).toDouble() || Math.abs(frac - (q["t"] as Number).toDouble()) > 0.01)
                bad.add("py near_line: $d m from ${q["line"]} at fraction $frac, expected ${q["t"]}")
            if (h.at(pl[0].e, pl[0].n) >= h.at(pl.last().e, pl.last().n)) bad.add("py near_line: ${q["line"]} is not oriented bottom to top")
        }
        for ((key, sign, lim) in listOf(Triple("uphill", 1.0, "min_gain_m"), Triple("downhill", -1.0, "min_drop_m"))) {
            val q = py[key] as? Map<String, Any?> ?: continue
            val a = lookup(out, out.prev, q["obj"] as String)?.get("at") as? List<*>
            val b = lookup(out, out.effective, q["obj"] as String)?.get("at") as? List<*>
            if (a == null || b == null) { bad.add("py $key: object missing"); continue }
            val gain = sign * (h.at((b[0] as Number).toDouble(), (b[1] as Number).toDouble()) - h.at((a[0] as Number).toDouble(), (a[1] as Number).toDouble()))
            if (gain < (q[lim] as Number).toDouble()) bad.add("py $key: height change $gain m")
        }
        return bad
    }

    @Test
    fun allGoldenCases() {
        val dir = Fixtures.file("tools/sitedoc/golden") ?: throw AssertionError("tools/sitedoc/golden is missing")
        val n = runDir("golden", listOf(dir))
        assertTrue("expected the 77 golden cases, found $n", n >= 77)
    }

    /**
     * Optional: random golden-format cases whose expect was computed by ops.py (a differential run against Python).
     * Set SKIIN_OPS_DIFF_DIRS to one or more directories separated by ';'. Without it this test does nothing.
     */
    @Test
    fun differentialCases() {
        val env = System.getenv("SKIIN_OPS_DIFF_DIRS")
        org.junit.Assume.assumeTrue("SKIIN_OPS_DIFF_DIRS is not set", !env.isNullOrBlank())
        val dirs = env!!.split(';').filter { it.isNotBlank() }.map { java.io.File(it) }
        runDir("differential", dirs)
    }

    private fun runDir(label: String, dirs: List<java.io.File>): Int {
        val files = dirs.flatMap { d -> (d.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).sortedBy { it.name } }
        assertTrue("no cases in $dirs", files.isNotEmpty())
        val fails = ArrayList<String>()
        for (f in files) {
            val c = DocJson.parseObj(f.readText(Charsets.UTF_8))
            val bad = try {
                check(c, runCase(c))
            } catch (ex: Throwable) {
                listOf("crash: $ex " + ex.stackTrace.take(4).joinToString(" < "))
            }
            if (bad.isNotEmpty()) fails.add("FAIL ${f.parentFile.name}/${f.name}\n    " + bad.joinToString("\n    "))
        }
        println("DocOps $label: ${files.size - fails.size}/${files.size} pass")
        if (fails.isNotEmpty()) fail("${fails.size}/${files.size} $label cases fail:\n" + fails.joinToString("\n"))
        return files.size
    }

    @Test
    fun mintMatchesPython() {
        // ops.mint('g-owner-h', 'n1'), the u: id case 13 uses
        assertEquals("u:38b59061-b351-32de-8cfb-71bfcdcc8b41", DocOps.mint("g-owner-h", "n1"))
    }

    @Test
    fun rulesAssetIsTheToolsCopy() {
        // v2/app does not ship rules.json yet; when it does (any of these paths), it must equal the tools copy
        val tools = DocJson.canonical(DocJson.parse(Fixtures.text("tools/sitedoc/rules.json")))
        for (rel in listOf("v2/app/src/main/assets/maps/rules.json", "v2/app/src/main/assets/sitedoc/rules.json", "app/src/main/assets/sitedoc/rules.json")) {
            val f = Fixtures.file(rel) ?: continue
            assertEquals(rel, tools, DocJson.canonical(DocJson.parse(f.readText(Charsets.UTF_8))))
        }
    }
}
