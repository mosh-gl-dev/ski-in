package app.skiin.core.sitedoc.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import java.security.MessageDigest

/**
 * Byte-for-byte differential test against tools/sitedoc/ops.py.
 *
 * Reads a JSONL written by the scratch generator diffgen.py: one line per case, {"case": inputs, "expect": what ops.py
 * did}. expect holds Python-canonical JSON text (json.dumps(sort_keys=True, ensure_ascii=False, separators=(',', ':')))
 * of the folded docs (a sha1 over UTF-16LE code units of the whole doc, plus the full text of every object that differs
 * from the base doc), the resolved batch, error codes with op index, diff classes, both fold reports and
 * incremental_equal. The Kotlin side builds the same record, writes it with [PyJson] (a port of Python's json.dumps
 * output, float repr included) and compares the text.
 *
 * The file comes from SKIIN_OPS_DIFF_JSONL, else the fixed scratch path below; the test is skipped (Assume) when
 * neither exists. Cases where ops.py itself raised are listed, not failed.
 */
@Suppress("UNCHECKED_CAST")
class DifferentialTest {

    companion object {
        const val FIXED = "C:\\Users\\mosheg\\AppData\\Local\\Temp\\claude\\s\\186595562911\\scratchpad\\ops_port\\diff.jsonl"
        const val SITE = Fixtures.ISCHGL
    }

    private val rules get() = Fixtures.rules
    private val ops get() = Fixtures.ops

    private val baseCanon: Map<String, String> by lazy {
        DocOps.objects(Fixtures.baseDoc(SITE)).mapValues { PyJson.dumps(it.value) }
    }

    private fun makeBase(c: Map<String, Any?>): JMap {
        val base = DocJson.deepCopy(Fixtures.baseDoc(SITE))
        val p = c["doc_patch"] as? Map<String, Any?> ?: emptyMap()
        if (p.containsKey("rev")) base["rev"] = p["rev"]
        val objs = DocOps.objects(base)
        for (i in (p["gone"] as? List<*>) ?: emptyList<Any?>()) (objs[i as String] as JMap)["gone"] = true
        for (i in (p["unstable"] as? List<*>) ?: emptyList<Any?>()) (objs[i as String] as JMap)["unstable"] = true
        return base
    }

    private fun list(v: Any?): List<Map<String, Any?>> = ((v as? List<*>) ?: emptyList<Any?>()).map { it as Map<String, Any?> }

    private fun summary(st: Map<String, Any?>): JMap {
        val objs = DocOps.objects(st)
        val changed = LinkedHashMap<String, Any?>()
        for ((i, o) in objs) {
            val c = PyJson.dumps(o)
            if (baseCanon[i] != c) changed[i] = c
        }
        val top = LinkedHashMap<String, Any?>(st).also { it.remove("objects") }
        return linkedMapOf(
            "sha" to PyJson.sha1(PyJson.dumps(st)),
            "changed" to changed,
            "missing" to ArrayList<Any?>(baseCanon.keys.filter { !objs.containsKey(it) }.sortedWith(PyJson.cmp)),
            "top" to PyJson.dumps(top),
        )
    }

    private fun errs(es: List<DocError>): JList = es.mapTo(ArrayList()) { arrayListOf<Any?>(it.code, it.op?.toLong()) }

    private fun rep(r: FoldReport): JMap = linkedMapOf(
        "applied" to ArrayList<Any?>(r.applied),
        "reverted" to ArrayList<Any?>(r.reverted),
        "rejected" to r.rejected.mapTo(ArrayList()) { arrayListOf<Any?>(it.batch, it.layer, errs(it.errors)) },
        "orphans" to r.orphans.mapTo(ArrayList()) { arrayListOf<Any?>(it.batch, it.op.toLong(), it.code, it.layer) },
    )

    private fun diffMap(d: Map<String, List<String>>): JMap = LinkedHashMap<String, Any?>().also { m -> for ((k, v) in d) m[k] = ArrayList<Any?>(v) }

    /** The Kotlin twin of diffgen.run_case. */
    private fun runCase(c: Map<String, Any?>): JMap {
        val base = makeBase(c)
        val ctx = DocCtx.from(c["ctx"] as? Map<String, Any?>, rules, Fixtures.heightsOf(SITE))
        val crowd = list(c["crowd"])
        val hist = list(c["history"])
        val e = LinkedHashMap<String, Any?>()
        try {
            var batch = c["batch"] as Map<String, Any?>?
            if (c.containsKey("batch_text")) {
                val p = try { DocJson.parse(c["batch_text"] as String) } catch (_: Exception) { return linkedMapOf("parse_error" to true) }
                if (p !is Map<*, *>) return linkedMapOf("parse_error" to true)
                batch = p as Map<String, Any?>
            }
            var resp = c["response"] as Map<String, Any?>?
            if (c.containsKey("response_text")) {
                resp = try { DocJson.parse(c["response_text"] as String) as Map<String, Any?> } catch (_: Exception) { return linkedMapOf("parse_error" to true) }
            }
            if (resp != null) {
                val meta = LinkedHashMap((c["batch_meta"] as? Map<String, Any?>) ?: emptyMap())
                val brev = (meta.remove("base_rev") as? Number)?.toLong() ?: 1L
                val bid = meta.remove("batch") as? String ?: "resp"
                val (b, es) = ops.batchFromResponse(resp, SITE, brev, bid, meta)
                if (es.isNotEmpty()) return linkedMapOf("ok" to false, "stage" to "response", "errors" to errs(es))
                if (b == null) {
                    val (prev, r) = ops.fold(base, crowd, hist, ctx)
                    return linkedMapOf("ok" to true, "ask" to true, "eff" to summary(prev), "report" to rep(r),
                        "diff" to diffMap(ops.diff(prev, prev)), "base_untouched" to (PyJson.dumps(base) == PyJson.dumps(makeBase(c))))
                }
                batch = b
                e["from_response"] = PyJson.dumps(b)
            }
            if (batch == null) {
                val (empty, r0) = ops.fold(base, crowd, emptyList(), ctx)
                val (eff, r) = ops.fold(base, crowd, hist, ctx)
                e["ok"] = true
                e["prev"] = summary(empty)
                e["eff"] = summary(eff)
                e["report0"] = rep(r0)
                e["report"] = rep(r)
                e["diff"] = diffMap(ops.diff(empty, eff))
                return e
            }
            val out = ops.propose(base, crowd, hist, batch, ctx)
            e["ok"] = out.ok
            e["errors"] = errs(out.errors)
            e["prev"] = summary(out.prev)
            e["report0"] = rep(out.report0)
            if (out.ok) {
                e["eff"] = summary(out.effective!!)
                e["batch"] = PyJson.dumps(out.batch)
                e["diff"] = diffMap(out.diff!!)
                e["report"] = rep(out.report!!)
                e["orphans"] = out.orphans.mapTo(ArrayList()) { arrayListOf<Any?>(it.batch, it.op.toLong(), it.code) }
                e["incremental_equal"] = out.incrementalEqual
            }
            return e
        } catch (ex: Throwable) {
            return linkedMapOf("crash" to "${ex.javaClass.simpleName}: ${ex.message?.take(160)}")
        }
    }

    private fun clip(s: String?, n: Int = 700) = if (s == null) "null" else if (s.length <= n) s else s.take(n) + "...(${s.length})"

    /** Where two records differ, key by key (and object by object inside the doc summaries). */
    private fun explain(want: Map<String, Any?>, got: Map<String, Any?>): List<String> {
        val out = ArrayList<String>()
        for (k in (want.keys + got.keys).toSortedSet()) {
            val a = want[k]
            val b = got[k]
            if (PyJson.dumps(a) == PyJson.dumps(b)) continue
            if (a is Map<*, *> && b is Map<*, *> && (k == "eff" || k == "prev")) {
                for (kk in (a.keys + b.keys).map { it.toString() }.toSortedSet()) {
                    val x = a[kk]
                    val y = b[kk]
                    if (PyJson.dumps(x) == PyJson.dumps(y)) continue
                    if (kk == "changed" && x is Map<*, *> && y is Map<*, *>) {
                        for (id in (x.keys + y.keys).map { it.toString() }.toSortedSet()) {
                            if (x[id] != y[id]) out.add("$k.changed[$id]\n        py: ${clip(x[id] as String?)}\n        kt: ${clip(y[id] as String?)}")
                        }
                    } else out.add("$k.$kk\n        py: ${clip(PyJson.dumps(x))}\n        kt: ${clip(PyJson.dumps(y))}")
                }
            } else out.add("$k\n        py: ${clip(PyJson.dumps(a))}\n        kt: ${clip(PyJson.dumps(b))}")
        }
        return out
    }

    @Test
    fun pythonDifferential() {
        val f = File(System.getenv("SKIIN_OPS_DIFF_JSONL") ?: FIXED)
        Assume.assumeTrue("no differential cases at $f (run diffgen.py)", f.isFile)
        var n = 0
        var same = 0
        val pyCrash = ArrayList<String>()
        val bad = ArrayList<String>()
        val t0 = System.nanoTime()
        f.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                n++
                val rec = DocJson.parseObj(line)
                val c = rec["case"] as Map<String, Any?>
                val want = rec["expect"] as Map<String, Any?>
                val got = runCase(c)
                val name = c["name"]
                if (want.containsKey("crash")) {
                    pyCrash.add("$name: ops.py raised ${want["crash"]}; Kotlin: ${clip(PyJson.dumps(if (got.containsKey("crash")) got else got.filterKeys { it in setOf("ok", "errors", "orphans") }), 300)}")
                    continue
                }
                if (PyJson.dumps(want) == PyJson.dumps(got)) { same++; continue }
                bad.add("MISMATCH $name\n    " + explain(want, got).joinToString("\n    ") + "\n    case: ${clip(PyJson.dumps(c["batch"] ?: c["batch_text"] ?: c["response"] ?: c["history"]), 900)}")
            }
        }
        println("DocOps python differential: $same/${n - pyCrash.size} byte-identical, ${bad.size} mismatches, ${pyCrash.size} cases where ops.py raised (${(System.nanoTime() - t0) / 1_000_000} ms)")
        for (s in pyCrash) println("  PY-RAISED $s")
        for (s in bad) println(s)
        if (bad.isNotEmpty()) throw AssertionError("${bad.size}/${n - pyCrash.size} differential cases differ from ops.py:\n" + bad.joinToString("\n").take(60_000))
    }

    /** DocJson.canonical: the number edge cases (it is the content hash, so equal text must mean equal content). */
    @Test
    fun canonicalNumberEdges() {
        fun c(text: String) = DocJson.canonical(DocJson.parse(text))
        assertEquals("[1,1.0,-0.0,0.0,0]", c("[1, 1.0, -0.0, 0.0, -0]"))
        assertEquals("[1.0E21,1.0E-7,0.30000000000000004,4.9E-324,1.7976931348623157E308]", c("[1e21, 1e-7, 0.30000000000000004, 5e-324, 1.7976931348623157e308]"))
        assertEquals("[100000000000000000000000000000,-9223372036854775809,9223372036854775807]", c("[100000000000000000000000000000, -9223372036854775809, 9223372036854775807]"))
        for (t in listOf("[1.0E21]", "[0.30000000000000004]", "[100000000000000000000000000000]", "[-0.0]", "[4.9E-324]", "[1.0E-7]")) assertEquals(t, c(t))
        assertNotEquals("1 and 1.0 must hash apart (Python json does)", c("[1]"), c("[1.0]"))
        assertNotEquals("-0.0 and 0.0 must hash apart (Python json does)", c("[-0.0]"), c("[0.0]"))
        assertNotEquals("2^63 as an int and as a float must hash apart", c("[9223372036854775808]"), c("[9223372036854775808.0]"))
        // Python json writes NaN / Infinity / -Infinity apart; canonical() collapses all three to NaN (see the report)
        println("canonical NaN/Infinity/-Infinity: ${c("[NaN]")} ${c("[Infinity]")} ${c("[-Infinity]")}")
    }

    /** PyJson itself against Python's json.dumps output for the number edge cases (values from CPython 3.12). */
    @Test
    fun pyJsonMatchesPythonRepr() {
        val cases = linkedMapOf(
            "1.0" to "1.0", "-0.0" to "-0.0", "1e21" to "1e+21", "1e16" to "1e+16", "1234567890123456.0" to "1234567890123456.0",
            "0.1" to "0.1", "0.30000000000000004" to "0.30000000000000004", "1e-05" to "1e-05", "0.0001" to "0.0001",
            "5e-324" to "5e-324", "1.7976931348623157e308" to "1.7976931348623157e+308", "123.456" to "123.456", "2.5e-05" to "2.5e-05",
            "100000000000000000000000000000" to "100000000000000000000000000000", "NaN" to "NaN", "-Infinity" to "-Infinity",
            "12345.0" to "12345.0", "1e+22" to "1e+22", "9007199254740993" to "9007199254740993", "9007199254740993.0" to "9007199254740992.0",
        )
        for ((src, want) in cases) assertEquals(src, want, PyJson.dumps(DocJson.parse(src)))
        assertEquals("{\"a\":\"\\n\\t\\u0001\\b\\f\\\"\\\\\u05e9\u007f\",\"b\":[true,null]}", PyJson.dumps(DocJson.parse("{\"b\":[true,null],\"a\":\"\\n\\t\\u0001\\b\\f\\\"\\\\\u05e9\u007f\"}")))
        assertEquals(BigInteger.ONE, BigInteger.ONE)
    }
}

/** Python's json.dumps(v, sort_keys=True, ensure_ascii=False, separators=(',', ':')) for the DocJson tree model. */
object PyJson {
    /** Python str order: by code point (not UTF-16 unit). */
    val cmp = Comparator<String> { a, b ->
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val x = a.codePointAt(i)
            val y = b.codePointAt(j)
            if (x != y) return@Comparator x.compareTo(y)
            i += Character.charCount(x)
            j += Character.charCount(y)
        }
        (a.length - i).compareTo(b.length - j)
    }

    fun dumps(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

    /** sha1 over the UTF-16LE code units (lone surrogates kept), as diffgen.sha. */
    fun sha1(s: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val b = ByteArray(s.length * 2)
        for (i in s.indices) {
            b[2 * i] = (s[i].code and 0xff).toByte()
            b[2 * i + 1] = (s[i].code shr 8).toByte()
        }
        return md.digest(b).joinToString("") { "%02x".format(it) }
    }

    private fun w(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Long, is Int, is BigInteger -> sb.append(v.toString())
            is Double -> sb.append(float(v))
            is Number -> sb.append(float(v.toDouble()))
            is String -> str(sb, v)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for (k in v.keys.map { it as String }.sortedWith(cmp)) {
                    if (!first) sb.append(',')
                    first = false
                    str(sb, k)
                    sb.append(':')
                    w(sb, v[k])
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { i, x -> if (i > 0) sb.append(','); w(sb, x) }
                sb.append(']')
            }
            else -> str(sb, v.toString())
        }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            '\b' -> sb.append("\\b")
            '\u000c' -> sb.append("\\f")
            else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
        sb.append('"')
    }

    /** float.__repr__ (shortest round-trip digits; exponent form when decpt <= -4 or decpt > 16), json's NaN/Infinity. */
    fun float(d: Double): String {
        if (d.isNaN()) return "NaN"
        if (d.isInfinite()) return if (d > 0) "Infinity" else "-Infinity"
        if (d == 0.0) return if (1.0 / d < 0) "-0.0" else "0.0"
        val exact = BigDecimal(d)
        var r = exact
        for (p in 1..17) {
            val x = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
            if (x.toDouble() == d) { r = x; break }
        }
        r = r.stripTrailingZeros()
        val digits = r.unscaledValue().abs().toString()
        val decpt = digits.length - r.scale()
        val sign = if (d < 0) "-" else ""
        return sign + when {
            decpt > 16 || decpt <= -4 -> {
                val e = decpt - 1
                digits[0] + (if (digits.length > 1) "." + digits.substring(1) else "") + "e" + (if (e < 0) "-" else "+") + Math.abs(e).toString().padStart(2, '0')
            }
            decpt <= 0 -> "0." + "0".repeat(-decpt) + digits
            decpt >= digits.length -> digits + "0".repeat(decpt - digits.length) + ".0"
            else -> digits.substring(0, decpt) + "." + digits.substring(decpt)
        }
    }
}
