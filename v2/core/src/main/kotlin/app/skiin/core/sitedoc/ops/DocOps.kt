package app.skiin.core.sitedoc.ops

import java.math.BigInteger
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The ops core of the map document: a port of tools/sitedoc/ops.py (docs/MAPDOC-PLAN.md, step 4a), moved from the
 * first app (app.skiin.planet.doc) into plain-Kotlin core. Both run tools/sitedoc/golden/\*.json (GoldenTest).
 * Keep the two in step: same error codes, same change classes, same rounding (half up), same deterministic u: ids.
 *
 * The engine works on the raw JSON tree and returns the folded raw doc; to draw it, [toRender] serializes it
 * for the one render parser (app.skiin.core.sitedoc.SiteDocParser).
 *
 *     val (effective, report) = ops.fold(base, crowd, personal, ctx)   // pure
 *     val out = ops.propose(base, crowd, personal, batch, ctx)         // resolve + validate + fold + diff
 *     val changes = ops.diff(prev, effective)                          // ids by change class
 *
 * Docs, batches and ops are plain JSON trees (see DocJson). Frame: site metres [e, n].
 */

class OpError(val code: String, val msg: String) : Exception("$code: $msg")

private fun err(code: String, msg: String): Nothing = throw OpError(code, msg)

/** Ground height in metres at site metres (e, n): the fixture grid ([HeightsGrid]) or a DEM on the phone. */
fun interface DocHeights {
    fun at(e: Double, n: Double): Double
}

data class Pt(val e: Double, val n: Double)

/** Per-turn context: camera, finger, GPS, profile. Positions are site metres. */
class DocCtx(
    val spanM: Double,
    val headingDeg: Double = 0.0,
    val finger: Pt? = null,
    val me: Pt? = null,
    val focusPoint: Pt? = null,
    val fingerCandidates: List<String> = emptyList(),
    val profile: String = "phone",
    val heights: DocHeights? = null,
) {
    companion object {
        /** From the JSON form ops.Ctx takes ("heights": false drops the height function). */
        fun from(d: Map<String, Any?>?, rules: DocRules, heights: DocHeights?): DocCtx {
            val m = d ?: emptyMap()
            // float() as ops.Ctx and anchor_point; a point that is not two numbers is no point (ops.py raises on use)
            fun pt(v: Any?): Pt? = (v as? List<*>)?.takeIf { it.size >= 2 }?.let {
                try { Pt(DocOps.pyFloatOf(it[0]), DocOps.pyFloatOf(it[1])) } catch (_: IllegalArgumentException) { null }
            }
            fun num(k: String, dflt: Double): Double = if (m.containsKey(k)) DocOps.pyFloatOf(m[k]) else dflt
            return DocCtx(
                spanM = num("span_m", rules.spanMDefault),
                headingDeg = num("heading_deg", 0.0),
                finger = pt(m["finger"]), me = pt(m["me"]), focusPoint = pt(m["focus_point"]),
                fingerCandidates = (m["finger_candidates"] as? List<*>)?.map { it.toString() } ?: emptyList(),
                profile = m["profile"] as? String ?: "phone",
                heights = if (m.containsKey("heights") && !DocJson.truthy(m["heights"])) null else heights,
            )
        }
    }
}

data class DocError(val code: String, val op: Int?, val msg: String)
/** Batch ids are the raw JSON values of the stored batches (a string when the batch passed batch_schema). */
data class Orphan(val batch: Any?, val op: Int, val code: String, val msg: String, var layer: String = "")
data class Rejected(val batch: Any?, val layer: String, val errors: List<DocError>)

class FoldReport {
    val applied = ArrayList<Any?>()
    val rejected = ArrayList<Rejected>()
    val orphans = ArrayList<Orphan>()
    val reverted = ArrayList<Any?>()
}

class BatchResult(val state: JMap, val resolved: JMap?, val errors: List<DocError>, val orphans: List<Orphan>)

class Proposal(
    val ok: Boolean,
    val errors: List<DocError>,
    val prev: JMap,
    val report0: FoldReport,
    val batch: JMap? = null,
    val effective: JMap? = null,
    val diff: Map<String, List<String>>? = null,
    val orphans: List<Orphan> = emptyList(),
    val report: FoldReport? = null,
    val incrementalEqual: Boolean? = null,
)

@Suppress("UNCHECKED_CAST")
class DocOps(
    val rules: DocRules,
    /** Model names of models.bin (prop/place 'model'). */
    models: Collection<String>,
    /** ops_schema.json and batch_schema.json; without them the SCHEMA checks are skipped. */
    val opsSchema: Map<String, Any?>? = null,
    val batchSchema: Map<String, Any?>? = null,
) {
    private val models: Map<String, String> = models.associateBy { it.lowercase() }

    companion object {
        val CLASSES = listOf("PROPS_LIVE", "PROPS_REBUILD", "HIDE", "GEOM", "NEW", "TERRAIN")
        private val REF_WORDS = listOf("finger", "me", "focus_point", "prev")

        /**
         * Half-up rounding to whole metres, as ops.rnd. Python's int() raises on NaN and infinity; here that is a PROP
         * error, so a NaN finger, span or heading can never put an object silently at the site centre (floor(NaN)
         * would be 0) or at Long.MAX_VALUE.
         */
        fun rnd(x: Double): Long {
            if (!x.isFinite()) err("PROP", "the point is not a finite number ($x)")
            return floor(x + 0.5).toLong()
        }

        /** Python str.isspace() for one code point (CPython 3.12, Unicode 15: bidi WS/B/S or category Zs). */
        fun pyIsSpace(cp: Int): Boolean = cp in 0x09..0x0d || cp in 0x1c..0x20 || cp == 0x85 || cp == 0xa0 || cp == 0x1680 ||
            cp in 0x2000..0x200a || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000

        /** Python str.strip() with no argument (Kotlin trim() keeps U+0085 NEL, Python strips it). */
        fun pyStrip(s: String): String {
            var a = 0
            var b = s.length
            while (a < b && pyIsSpace(s.codePointAt(a))) a += Character.charCount(s.codePointAt(a))
            while (b > a && pyIsSpace(s.codePointBefore(b))) b -= Character.charCount(s.codePointBefore(b))
            return s.substring(a, b)
        }

        /** Zero of every run of Unicode decimal digits (category Nd) in CPython 3.12 / Unicode 15, each run 0..9. */
        private val DECIMAL_ZEROS = intArrayOf(
            0x30, 0x660, 0x6F0, 0x7C0, 0x966, 0x9E6, 0xA66, 0xAE6, 0xB66, 0xBE6, 0xC66, 0xCE6, 0xD66, 0xDE6, 0xE50, 0xED0,
            0xF20, 0x1040, 0x1090, 0x17E0, 0x1810, 0x1946, 0x19D0, 0x1A80, 0x1A90, 0x1B50, 0x1BB0, 0x1C40, 0x1C50, 0xA620,
            0xA8D0, 0xA900, 0xA9D0, 0xA9F0, 0xAA50, 0xABF0, 0xFF10, 0x104A0, 0x10D30, 0x11066, 0x110F0, 0x11136, 0x111D0,
            0x112F0, 0x11450, 0x114D0, 0x11650, 0x116C0, 0x11730, 0x118E0, 0x11950, 0x11C50, 0x11D50, 0x11DA0, 0x11F50,
            0x16A60, 0x16AC0, 0x16B50, 0x1D7CE, 0x1D7D8, 0x1D7E2, 0x1D7EC, 0x1D7F6, 0x1E140, 0x1E2F0, 0x1E4F0, 0x1E950, 0x1FBF0,
        )

        /** unicodedata.decimal(chr(cp)), or -1. */
        fun pyDecimal(cp: Int): Int {
            var lo = 0
            var hi = DECIMAL_ZEROS.size - 1
            while (lo <= hi) {                                     // the last zero <= cp
                val mid = (lo + hi) ushr 1
                if (DECIMAL_ZEROS[mid] <= cp) lo = mid + 1 else hi = mid - 1
            }
            return if (hi >= 0 && cp - DECIMAL_ZEROS[hi] < 10) cp - DECIMAL_ZEROS[hi] else -1
        }

        private val floatRe = Regex("^[+-]?(\\d(_?\\d)*(\\.(\\d(_?\\d)*)?)?|\\.\\d(_?\\d)*)([eE][+-]?\\d(_?\\d)*)?$")
        private val infRe = Regex("^[+-]?(inf|infinity|nan)$", RegexOption.IGNORE_CASE)

        /**
         * Python float(s) for a string, or null where Python raises ValueError. As CPython, every Unicode decimal digit
         * becomes its ASCII digit and every whitespace a space first ("６", "٣", "۱۲" are numbers), then the ASCII
         * grammar (underscores between digits, inf / infinity / nan) applies.
         */
        fun pyFloat(s0: String): Double? {
            val sb = StringBuilder(s0.length)
            var i = 0
            while (i < s0.length) {
                val cp = s0.codePointAt(i)
                i += Character.charCount(cp)
                val d = pyDecimal(cp)
                when {
                    pyIsSpace(cp) -> sb.append(' ')
                    d >= 0 -> sb.append('0' + d)
                    cp < 127 -> sb.append(cp.toChar())
                    else -> return null
                }
            }
            val s = sb.toString().trim(' ', '\t', '\n', '\u000b', '\u000c', '\r')
            return when {
                floatRe.matches(s) -> s.replace("_", "").toDouble()
                infRe.matches(s) -> if (s.lowercase().endsWith("nan")) Double.NaN else if (s.startsWith("-")) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
                else -> null
            }
        }

        /** Python float(v) for a JSON value: bool and numbers, and strings as [pyFloat]; else IllegalArgumentException. */
        fun pyFloatOf(v: Any?): Double = when (v) {
            is Boolean -> if (v) 1.0 else 0.0
            is Number -> v.toDouble()
            is String -> pyFloat(v) ?: throw IllegalArgumentException("could not convert string to float: ${v.take(40)}")
            else -> throw IllegalArgumentException("float() argument must be a string or a number, not $v")
        }

        /** Python str(v) for a batch id in a minted name ('skiin:%s:%s'). */
        fun pyStr(v: Any?): String = when (v) {
            null -> "None"
            is Boolean -> if (v) "True" else "False"
            is Double -> if (v.isFinite() && v == floor(v) && Math.abs(v) < 1e16) v.toLong().toString() + ".0" else v.toString()
            else -> v.toString()
        }

        /** A value as a Python set/dict key: True == 1 == 1.0 hash alike. */
        fun pyKey(v: Any?): Any? = when (v) {
            is Boolean -> if (v) 1L else 0L
            is Int -> v.toLong()
            is Double -> if (v.isFinite() && v == floor(v) && Math.abs(v) < 9.2e18) v.toLong() else v
            else -> v
        }

        /** u:<uuid v3 of 'skiin:<batch>:<tmp>'>, the same as ops.mint (java.util.UUID.nameUUIDFromBytes). */
        fun mint(batchId: Any?, tmp: String): String =
            "u:" + java.util.UUID.nameUUIDFromBytes("skiin:${pyStr(batchId)}:$tmp".toByteArray(Charsets.UTF_8))

        fun lower(v: Any?): Any? = if (v is String) v.lowercase() else v

        /** Python isinstance(v, (int, float)) without bool; BigInteger is a JSON integer too big for a Long. */
        private fun isNum(v: Any?) = v is Long || v is Double || v is Int || v is BigInteger
        private fun truthy(v: Any?) = DocJson.truthy(v)
        private fun obj(v: Any?): JMap = v as JMap
        private fun pt(v: Any?): Pt = (v as List<*>).let { Pt(pyFloatOf(it[0]), pyFloatOf(it[1])) }
        private fun poly(v: Any?): List<Pt> = (v as List<*>).map { pt(it) }
        fun objects(st: Map<String, Any?>): JMap = st["objects"] as JMap
    }

    // ---------------------------------------------------------------- schema (the subset the schema files use)

    private fun ieq(a: Any?, b: Any?) = a is String && b is String && a.lowercase() == b.lowercase()

    private fun deref(root: Map<String, Any?>, ref: String): Map<String, Any?> {
        var cur: Any? = root
        for (part in ref.trimStart('#', '/').split('/')) cur = (cur as Map<String, Any?>)[part]
        return cur as Map<String, Any?>
    }

    /** Errors of value against a schema (enum/const compare case-insensitively, as ops.schema_errors). */
    fun schemaErrors(value: Any?, root: Map<String, Any?>?, node0: Map<String, Any?>? = null, path: String = "$"): List<String> {
        if (root == null) return emptyList()
        val node = node0 ?: root
        node["\$ref"]?.let { return schemaErrors(value, root, deref(root, it as String), path) }
        node["anyOf"]?.let { a ->
            val alts = a as List<Map<String, Any?>>
            if (value is Map<*, *> && value.containsKey("op")) {
                for (alt in alts) {
                    val tgt = alt["\$ref"]?.let { deref(root, it as String) } ?: alt
                    val c = ((tgt["properties"] as? Map<String, Any?>)?.get("op") as? Map<String, Any?>)?.get("const")
                    if (c != null && ieq(c, value["op"])) return schemaErrors(value, root, alt, path)
                }
            }
            for (alt in alts) if (schemaErrors(value, root, alt, path).isEmpty()) return emptyList()
            return listOf("$path: matches none of the alternatives")
        }
        val out = ArrayList<String>()
        if (node.containsKey("const")) {
            val c = node["const"]
            if (!(DocJson.eq(value, c) || ieq(value, c))) return listOf("$path: must be $c")
        }
        node["enum"]?.let { e -> if ((e as List<*>).none { DocJson.eq(value, it) || ieq(value, it) }) return listOf("$path: $value not in enum") }
        node["type"]?.let { t ->
            val types = if (t is List<*>) t.map { it as String } else listOf(t as String)
            val ok = types.any { ty ->
                ty == "null" && value == null || ty == "string" && value is String || ty == "boolean" && value is Boolean ||
                    ty == "integer" && (value is Long || value is Int || value is BigInteger) || ty == "number" && isNum(value) ||
                    ty == "object" && value is Map<*, *> || ty == "array" && value is List<*>
            }
            if (!ok) return listOf("$path: not ${types.joinToString("/")}")
        }
        if (value is Map<*, *>) {
            val props = node["properties"] as? Map<String, Any?> ?: emptyMap()
            for (k in (node["required"] as? List<*>) ?: emptyList<Any?>()) if (!value.containsKey(k)) out.add("$path: missing $k")
            for ((k, v) in value) {
                val p = props[k as String]
                if (p != null) out += schemaErrors(v, root, p as Map<String, Any?>, "$path.$k")
                else if (node["additionalProperties"] == false) out.add("$path: unknown field $k")
            }
        }
        if (value is List<*> && node.containsKey("items")) {
            value.forEachIndexed { i, v -> out += schemaErrors(v, root, node["items"] as Map<String, Any?>, "$path[$i]") }
        }
        return out
    }

    /** JSON text that cannot be written as UTF-8 (lone surrogates from \ud800 escapes). */
    fun textErrors(value: Any?): List<String> = if (hasLoneSurrogate(value)) listOf("$: text with a lone surrogate") else emptyList()

    private fun hasLoneSurrogate(v: Any?): Boolean = when (v) {
        is String -> loneSurrogate(v)
        is Map<*, *> -> v.any { (k, x) -> (k is String && loneSurrogate(k)) || hasLoneSurrogate(x) }
        is List<*> -> v.any { hasLoneSurrogate(it) }
        else -> false
    }

    private fun loneSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) { i += 2; continue }
            if (c.isSurrogate()) return true
            i++
        }
        return false
    }

    // ---------------------------------------------------------------- canonical ops

    fun normAmount(amount: Any?, m: Any?): Any? {
        if (amount is Map<*, *>) return linkedMapOf<String, Any?>("m" to amount["m"])
        val a = lower(amount)
        if (a == null || a == "" || a == "none") return null
        if (a == "m") return linkedMapOf<String, Any?>("m" to m)
        return a
    }

    /** Lower-case a direction; for toward:/away: only the prefix (ids keep their spelling). */
    fun normDir(d: Any?): Any? {
        if (d !is String) return d
        val i = d.indexOf(':')
        return if (i >= 0) d.substring(0, i).lowercase() + d.substring(i) else d.lowercase()
    }

    fun normAnchor(a: Any?): Any? {
        if (a !is Map<*, *>) return a
        val out = linkedMapOf<String, Any?>("ref" to a["ref"], "where" to lower(if (truthy(a["where"])) a["where"] else "point"))
        if (out["where"] in listOf("along", "between", "beside") && a["t"] != null) out["t"] = a["t"]
        val side = lower(a["side"])
        if (side == "left" || side == "right") out["side"] = side
        if (truthy(a["to"])) out["to"] = a["to"]
        val off = a["offset"]
        if (off is Map<*, *>) {
            val d = off["dir"]
            val amt = normAmount(off["amount"], off["m"])
            if (truthy(d) && lower(d) != "none" && amt != null) out["offset"] = linkedMapOf("dir" to normDir(d), "amount" to amt)
        }
        return out
    }

    fun normProps(p: Any?): Any? = when (p) {
        is List<*> -> LinkedHashMap<String, Any?>().also { out -> for (kv in p) (kv as Map<*, *>).let { out[it["k"].toString()] = it["v"] } }
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { out ->
            for ((k, v) in p) {
                if (k == "station" && v is Map<*, *>) for ((kk, vv) in v) out["station.$kk"] = vv else out[k as String] = v
            }
        }
        else -> p
    }

    /** Dense (schema) or sparse (hand) op -> canonical. */
    fun normOp(op: Map<String, Any?>): JMap {
        val o = linkedMapOf<String, Any?>("op" to lower(op["op"]))
        for (k in listOf("id", "tmp", "batch", "text", "because", "radius_m", "delta_m")) {
            if (op.containsKey(k) && op[k] != null && op[k] != "" || k == "text" && op.containsKey(k)) o[k] = op[k]
        }
        for (k in listOf("kind", "end", "mode")) if (op[k] != null) o[k] = lower(op[k])
        if (op.containsKey("props")) o["props"] = normProps(op["props"])
        for (k in listOf("at", "to")) if (op[k] is Map<*, *>) o[k] = normAnchor(op[k])
        if (o["op"] == "nudge") {
            o["dir"] = normDir(op["dir"])
            o["amount"] = normAmount(op["amount"], op["m"])
        }
        return o
    }

    // ---------------------------------------------------------------- ids

    fun resolveId(st: Map<String, Any?>, raw: Any?, tmps: Map<String, String>): String {
        if (raw !is String || raw.isEmpty()) err("UNKNOWN_ID", "no id")
        tmps[raw]?.let { return it }
        val objs = objects(st)
        val aliases = st["aliases"] as? Map<String, Any?> ?: emptyMap()
        var x: Any? = raw
        for (i in 0 until 5) {
            if (x is String && objs.containsKey(x) && !truthy(obj(objs[x])["gone"])) return x
            if (x is String && aliases.containsKey(x)) { x = aliases[x]; continue }
            break
        }
        val low = raw.lowercase()
        if (objs.containsKey(low) && !truthy(obj(objs[low])["gone"])) return low
        val pre = raw.split(':')[0].lowercase()
        if (pre in rules.readOnlyKinds) err("KIND_OP", "$raw: ${pre}s are read-only")
        err("UNKNOWN_ID", raw)
    }

    // ---------------------------------------------------------------- geometry

    private fun plen(p: List<Pt>): Double {
        var s = 0.0
        for (i in 0 until p.size - 1) s += hypot(p[i + 1].e - p[i].e, p[i + 1].n - p[i].n)
        return s
    }

    /** Point and unit tangent at fraction t of the length of polyline p. */
    fun pointAt(p: List<Pt>, t: Double): Pair<Pt, Pt> {
        if (p.size == 1) return p[0] to Pt(1.0, 0.0)
        val goal = t * plen(p)
        var acc = 0.0
        for (i in 0 until p.size - 1) {
            val a = p[i]
            val b = p[i + 1]
            val s = hypot(b.e - a.e, b.n - a.n)
            if (s <= 0) continue
            if (acc + s >= goal || i == p.size - 2) {
                val f = min(max((goal - acc) / s, 0.0), 1.0)
                return Pt(a.e + f * (b.e - a.e), a.n + f * (b.n - a.n)) to Pt((b.e - a.e) / s, (b.n - a.n) / s)
            }
            acc += s
        }
        return p[p.size - 1] to Pt(1.0, 0.0)
    }

    fun nearestOn(p: List<Pt>, q: Pt): Pt {
        if (p.size == 1) return p[0]
        var best = -1.0
        var bq = p[0]
        for (i in 0 until p.size - 1) {
            val a = p[i]
            val b = p[i + 1]
            val dx = b.e - a.e
            val dy = b.n - a.n
            val l2 = dx * dx + dy * dy
            val f = if (l2 <= 0) 0.0 else min(max(((q.e - a.e) * dx + (q.n - a.n) * dy) / l2, 0.0), 1.0)
            val c = Pt(a.e + f * dx, a.n + f * dy)
            val d = hypot(c.e - q.e, c.n - q.n)
            if (best < 0 || d < best) { best = d; bq = c }
        }
        return bq
    }

    /** The lift as one polyline in line order (sections joined, a repeated joint point dropped). */
    fun liftChain(o: Map<String, Any?>): List<Pt> {
        val out = ArrayList<Pt>()
        for (sec in (o["sections"] as? List<*>) ?: emptyList<Any?>()) for (q in poly(obj(sec)["line"])) if (out.isEmpty() || out.last() != q) out.add(q)
        return out
    }

    /** True when the lift's line runs from top to bottom (zip lines, a few reversed ways). */
    fun liftReversed(o: Map<String, Any?>, h: DocHeights?): Boolean {
        val p = liftChain(o)
        if (h == null || p.size < 2) return false
        return h.at(p.last().e, p.last().n) < h.at(p[0].e, p[0].n)
    }

    fun liftOriented(o: Map<String, Any?>, h: DocHeights?): List<Pt> = liftChain(o).let { if (liftReversed(o, h)) it.reversed() else it }

    fun runPolys(o: Map<String, Any?>): List<List<Pt>> =
        if (o["kind"] == "run") ((o["segs"] as? List<*>) ?: emptyList<Any?>()).map { poly(obj(it)["line"]) } else listOf(poly(o["line"]))

    /** Points every ~step metres along every polyline, in order (deterministic). */
    private fun samples(polys: List<List<Pt>>, step: Double = 10.0): List<Pt> {
        val out = ArrayList<Pt>()
        for (p in polys) {
            for (i in 0 until p.size - 1) {
                val a = p[i]
                val b = p[i + 1]
                val s = hypot(b.e - a.e, b.n - a.n)
                val k = max(1, ceil(s / step).toInt())
                for (j in 0 until k) {
                    val f = j.toDouble() / k
                    out.add(Pt(a.e + f * (b.e - a.e), a.n + f * (b.n - a.n)))
                }
            }
            out.add(p.last())
        }
        return out
    }

    /** A run (or piece) at height fraction t (0 = its lowest point, 1 = its highest). */
    private fun runPoint(o: Map<String, Any?>, t: Double, h: DocHeights?): Pt {
        if (h == null) {
            if (o["kind"] == "seg") return pointAt(poly(o["line"]), t).first
            err("AMBIGUOUS", "no ground heights for a point on run ${o["ref"] ?: ""}")
        }
        val s = samples(runPolys(o))
        val hs = s.map { h.at(it.e, it.n) }
        val lo = hs.min()
        val hi = hs.max()
        val goal = lo + t * (hi - lo)
        var k = 0
        for (i in s.indices) if (Math.abs(hs[i] - goal) < Math.abs(hs[k] - goal)) k = i
        return s[k]
    }

    /** The representative point of an object: at for points, the middle (or t) of a line. */
    fun objPoint(o: Map<String, Any?>, h: DocHeights?, t: Double = 0.5): Pt = when (o["kind"]) {
        in rules.pointKinds -> pt(o["at"])
        "lift" -> pointAt(liftOriented(o, h), t).first
        else -> runPoint(o, t, h)
    }

    private fun objNearest(o: Map<String, Any?>, q: Pt): Pt {
        if (o["kind"] in rules.pointKinds) return pt(o["at"])
        val polys = if (o["kind"] == "lift") listOf(liftChain(o)) else runPolys(o)
        var bd = -1.0
        var bq = q
        for (p in polys) {
            val c = nearestOn(p, q)
            val d = hypot(c.e - q.e, c.n - q.n)
            if (bd < 0 || d < bd) { bd = d; bq = c }
        }
        return bq
    }

    fun amountM(ctx: DocCtx, amount: Any?): Double {
        val bit = min(max(rules.bitK * ctx.spanM, rules.bitMinM), rules.bitMaxM)
        if (amount is Map<*, *>) {
            val m = amount["m"]
            if (!isNum(m)) err("PROP", "amount m must be a number")
            val v = (m as Number).toDouble()
            val (lo, hi) = rules.ranges.getValue("offset_m")
            if (!(lo < v && v <= hi)) err("RANGE", "offset $m m (allowed up to ${hi.toInt()} m)")
            return v
        }
        val k = when (amount) { "bit" -> 1.0; "some" -> rules.amountSome; "lot" -> rules.amountLot; else -> err("PROP", "amount $amount") }
        if (bit.isNaN()) err("PROP", "the context's span_m is not a number")   // ops.py raises on the NaN later
        return min(k * bit, rules.amountMaxM)          // 'a lot' never exceeds the move limit
    }

    fun dirVector(st: Map<String, Any?>, ctx: DocCtx, d: Any?, base: Pt, tmps: Map<String, String>): Pt {
        when (d) {
            "north" -> return Pt(0.0, 1.0)
            "south" -> return Pt(0.0, -1.0)
            "east" -> return Pt(1.0, 0.0)
            "west" -> return Pt(-1.0, 0.0)
            "screen_left", "screen_right" -> {
                if (!ctx.headingDeg.isFinite()) err("PROP", "the context's heading_deg is not a finite number")   // ops.py raises later
                val h = Math.toRadians(ctx.headingDeg)          // heading: the compass bearing of screen-up
                val r = Pt(cos(h), -sin(h))
                return if (d == "screen_right") r else Pt(-r.e, -r.n)
            }
            "uphill", "downhill" -> {
                val h = ctx.heights ?: err("AMBIGUOUS", "no ground heights for $d")
                val s = rules.slopeStepM
                val gx = (h.at(base.e + s, base.n) - h.at(base.e - s, base.n)) / (2 * s)
                val gy = (h.at(base.e, base.n + s) - h.at(base.e, base.n - s)) / (2 * s)
                val g = hypot(gx, gy)
                if (g < rules.slopeMin) err("AMBIGUOUS", "the ground is flat here, $d is not clear")
                val sg = if (d == "uphill") 1.0 else -1.0
                return Pt(sg * gx / g, sg * gy / g)
            }
        }
        if (d is String && (d.startsWith("toward:") || d.startsWith("away:"))) {
            val i = d.indexOf(':')
            val kind = d.substring(0, i)
            val tid = resolveId(st, d.substring(i + 1), tmps)
            val o = obj(objects(st)[tid])
            if (truthy(o["deleted"])) err("STATE", "$tid is deleted")
            val q = objNearest(o, base)
            val v = Pt(q.e - base.e, q.n - base.n)
            val l = hypot(v.e, v.n)
            if (l < 1.0) err("AMBIGUOUS", "already at $tid")
            val sg = if (kind == "toward") 1.0 else -1.0
            return Pt(sg * v.e / l, sg * v.n / l)
        }
        err("PROP", "direction $d")
    }

    /** Anchor intent -> site metres (not rounded). */
    fun anchorPoint(st: Map<String, Any?>, ctx: DocCtx, a: Any?, tmps: Map<String, String>): Pt {
        if (a !is Map<*, *> || !truthy(a["ref"])) err("PROP", "anchor without ref")
        val where = if (a.containsKey("where")) a["where"] else "point"
        if (where !in rules.enums.getValue("where")) err("PROP", "where $where")
        val t0 = if (a.containsKey("t")) a["t"] else 0.5
        if (!isNum(t0)) err("PROP", "t must be a number")
        val t = (t0 as Number).toDouble()
        val (lo, hi) = rules.ranges.getValue("t")
        if (!(lo <= t && t <= hi)) err("RANGE", "t $t")
        val ref = a["ref"]
        val h = ctx.heights
        var base: Pt
        var tangent: Pt? = null
        if (ref == "finger" || ref == "me" || ref == "focus_point") {
            val p = when (ref) { "finger" -> ctx.finger; "me" -> ctx.me; else -> ctx.focusPoint } ?: err("UNKNOWN_ID", "the context has no $ref")
            base = p
            if (where != "point" && where != "beside") err("KIND_OP", "$ref is a point; where $where needs an object")
            // ops.py raises (ValueError) on a NaN point later; a bad GPS or camera value is an error here, not the site centre
            if (!p.e.isFinite() || !p.n.isFinite()) err("PROP", "the context's $ref is not a finite point")
        } else {
            val oid = resolveId(st, ref, tmps)
            val o = obj(objects(st)[oid])
            if (truthy(o["deleted"])) err("STATE", "$oid is deleted")
            val line = o["kind"] in rules.lineKinds
            if (where in listOf("bottom", "top", "along") && !line) err("KIND_OP", "$oid is a point; where $where needs a lift or a run")
            val tt = when (where) { "bottom" -> 0.0; "top" -> 1.0; "point" -> 0.5; else -> t }
            if (where == "between") {
                if (!truthy(a["to"])) err("PROP", "between needs to")
                val tid = resolveId(st, a["to"], tmps)
                val o2 = obj(objects(st)[tid])
                if (truthy(o2["deleted"])) err("STATE", "$tid is deleted")
                val p1 = objPoint(o, h)
                val p2 = objPoint(o2, h)
                base = Pt(p1.e + t * (p2.e - p1.e), p1.n + t * (p2.n - p1.n))
            } else if (o["kind"] == "lift") {
                val r = pointAt(liftOriented(o, h), tt)
                base = r.first
                tangent = r.second
            } else if (line) {
                base = runPoint(o, tt, h)
                val s = samples(runPolys(o))
                var k = 0
                var bd = Double.MAX_VALUE
                for (i in s.indices) {
                    val d = hypot(s[i].e - base.e, s[i].n - base.n)
                    if (d < bd) { bd = d; k = i }
                }
                val a0 = s[max(0, k - 1)]
                val b0 = s[min(s.size - 1, k + 1)]
                val l = hypot(b0.e - a0.e, b0.n - a0.n).let { if (it == 0.0) 1.0 else it }
                tangent = Pt((b0.e - a0.e) / l, (b0.n - a0.n) / l)
            } else {
                base = objPoint(o, h)
            }
        }
        if (where == "beside") {
            val dist = amountM(ctx, rules.besideDefault)
            val side = if (a.containsKey("side")) a["side"] else "right"
            val n = if (tangent != null) {                     // left/right of the line, looking from bottom to top
                if (side == "left") Pt(-tangent.n, tangent.e) else Pt(tangent.n, -tangent.e)
            } else dirVector(st, ctx, if (side == "left") "screen_left" else "screen_right", base, tmps)
            base = Pt(base.e + n.e * dist, base.n + n.n * dist)
        }
        val off = a["offset"]
        if (truthy(off)) {
            off as Map<*, *>
            val v = dirVector(st, ctx, off["dir"], base, tmps)
            val m = amountM(ctx, off["amount"])
            base = Pt(base.e + v.e * m, base.n + v.n * m)
        }
        return base
    }

    private fun checkSite(st: Map<String, Any?>, e: Long, n: Long) {
        val frame = st["frame"] as Map<String, Any?>
        val lim = (((frame["r_km"] as? Number)?.toDouble() ?: 10.0) + rules.siteEdgeKm) * 1000.0
        val d = hypot(e.toDouble(), n.toDouble())
        if (d > lim) err("OUTSIDE_SITE", "point ${d.toInt()} m from the site centre (limit ${lim.toInt()} m)")
    }

    // ---------------------------------------------------------------- props

    /** C0/C1 controls, line/paragraph separators, bidi embeddings/overrides/isolates and lone surrogates. */
    private fun ctrl(s: String): Boolean {
        if (loneSurrogate(s)) return true
        var i = 0
        while (i < s.length) {
            val o = s.codePointAt(i)
            if (o < 32 || o in 0x7f until 0xa0 || o == 0x2028 || o == 0x2029 || o in 0x202a..0x202e || o in 0x2066..0x2069) return true
            i += Character.charCount(o)
        }
        return false
    }

    fun checkProps(kind: String, props: Any?, allowEmpty: Boolean = false): JMap {
        if (props !is Map<*, *> || !(props.isNotEmpty() || allowEmpty)) err("PROP", "no props")
        val allowed = rules.propsByKind[kind] ?: emptyList()
        val out = LinkedHashMap<String, Any?>()
        for (k in props.keys.map { it.toString() }.sorted()) {
            var v = props[k]
            if (k !in allowed) err("PROP", "$kind has no prop $k")
            when (rules.propTypes.getValue(k)) {
                "text" -> {
                    if (v !is String) err("PROP", "$k must be text")
                    if (ctrl(v)) err("PROP", "$k has control characters")   // checked before strip
                    v = v.trim(' ')
                    if (pyStrip(v).isEmpty()) err("PROP", "$k is empty")
                    val mx = rules.textMax.getValue(k)
                    if (v.codePointCount(0, v.length) > mx) err("RANGE", "$k longer than $mx")
                }
                "int", "number" -> {
                    if (v is String) v = pyFloat(pyStrip(v)) ?: err("PROP", "$k must be a number")
                    if (v is Int) v = v.toLong()
                    if (!(v is Long || v is BigInteger || v is Double && v.isFinite())) err("PROP", "$k must be a number")
                    // a BigInteger passes as in Python (an int) and then fails the range check below (RANGE)
                    if (rules.propTypes[k] == "int") {
                        if (v is Double) {
                            if (v != floor(v)) err("PROP", "$k must be a whole number")
                            v = v.toLong()
                        }
                    } else if (v is Double && v == floor(v)) v = v.toLong()
                    val x = (v as Number).toDouble()
                    val (lo, hi) = rules.ranges.getValue(k)
                    if (!(lo <= x && x <= hi)) err("RANGE", "$k $v not in $lo..$hi")
                }
                "bool" -> {
                    if (v is String && pyStrip(v).lowercase() in listOf("true", "false")) v = pyStrip(v).lowercase() == "true"
                    if (v !is Boolean) err("PROP", "$k must be true or false")
                }
                "enum" -> {
                    if (k == "model") {
                        v = (v as? String)?.let { models[it.lowercase()] } ?: err("PROP", "model $v is not in models.bin")
                    } else {
                        val opts = rules.enums["$k.$kind"] ?: rules.enums.getValue(k)
                        val s = v as? String
                        v = opts.firstOrNull { s != null && it.lowercase() == pyStrip(s).lowercase() } ?: err("PROP", "$k $v not in $opts")
                    }
                }
                "colour" -> {
                    if (v !is String) err("PROP", "$k must be a colour")
                    val s = pyStrip(v).lowercase()
                    v = rules.palette[s] ?: if (s.length == 7 && s[0] == '#' && s.substring(1).all { it in "0123456789abcdef" }) s
                    else err("PROP", "$k $v: a palette name or #rrggbb")
                }
            }
            out[k] = v
        }
        return out
    }

    private fun putProps(o: JMap, props: Map<String, Any?>) {
        for ((k, v) in props) {
            if (k in rules.topLevelProps) o[k] = v
            else if (k.startsWith("station.")) {
                val p = o.getOrPut("props") { LinkedHashMap<String, Any?>() } as JMap
                (p.getOrPut("station") { LinkedHashMap<String, Any?>() } as JMap)[k.substring(8)] = v
            } else (o.getOrPut("props") { LinkedHashMap<String, Any?>() } as JMap)[k] = v
        }
        if (o["kind"] == "run" && props.containsKey("grade")) {   // the run's grade is the grade of all its segments
            for (s in (o["segs"] as? List<*>) ?: emptyList<Any?>()) obj(s).remove("grade")
        }
    }

    // ---------------------------------------------------------------- apply

    /** A tmp name must not shadow an id, an alias or a context word, and is used once per batch. */
    private fun checkTmp(st: Map<String, Any?>, tmp: Any?, tmps: Map<String, String>): String {
        val aliases = st["aliases"] as? Map<String, Any?> ?: emptyMap()
        if (tmp !is String || ':' in tmp || tmp.lowercase() in REF_WORDS || objects(st).containsKey(tmp) || aliases.containsKey(tmp) || ctrl(tmp))
            err("BATCH", "tmp name $tmp is not allowed (it looks like an id or a context word)")
        if (tmps.containsKey(tmp)) err("BATCH", "tmp $tmp used twice")
        return tmp
    }

    private fun basePoint(rin: Map<String, Any?>?, key: String = "at_m"): Pt? =
        if (rin != null && truthy(rin[key])) pt(rin[key]) else null

    private fun applyOp(
        st: JMap, op: JMap, i: Int, ctx: DocCtx, tmps: MutableMap<String, String>, bid: Any?,
        rin: Map<String, Any?>?, live: Boolean, deletedNow: MutableSet<String>, layer: List<Map<String, Any?>>,
    ): JMap {
        val name = op["op"]
        val objs = objects(st)

        fun target(): Pair<String, JMap> {
            val oid = resolveId(st, op["id"], tmps)
            val o = DocJson.deepCopy(obj(objs[oid]))              // copy on write: the work state shares untouched objects
            objs[oid] = o
            if (name !in (rules.opsByKind[o["kind"]] ?: emptyList())) err("KIND_OP", "${o["kind"]} does not take $name")
            if (truthy(o["unstable"]) && oid !in ctx.fingerCandidates) err("AMBIGUOUS", "$oid has no stable id; point at it")
            if (oid in deletedNow) err("BATCH", "$oid was deleted earlier in this batch")
            return oid to o
        }

        fun whereTo(anchor: Any?): LongArray {
            val p = (if (!live) basePoint(rin) else null) ?: anchorPoint(st, ctx, anchor, tmps)
            val r = longArrayOf(rnd(p.e), rnd(p.n))
            checkSite(st, r[0], r[1])
            return r
        }

        fun ll(p: LongArray): JList = arrayListOf(p[0], p[1])

        when (name) {
            "set" -> {
                val (oid, o) = target()
                if (truthy(o["deleted"])) err("STATE", "$oid is deleted")
                putProps(o, checkProps(o["kind"] as String, normProps(op["props"])))
                return linkedMapOf("id" to oid)
            }
            "add" -> {
                val kind = op["kind"]
                if (kind in rules.addNotYet) err("NOT_YET", "adding a $kind comes with lift geometry (step 9)")
                if (kind !in rules.addKinds) err("KIND_OP", "cannot add a $kind")
                kind as String
                val tmp = checkTmp(st, if (truthy(op["tmp"])) op["tmp"] else "add$i", tmps)
                val props = checkProps(kind, normProps(if (truthy(op["props"])) op["props"] else LinkedHashMap<String, Any?>()), allowEmpty = true)   // op.get("props") or {}
                val p = whereTo(op["at"])
                val u = (if (!live) rin?.get("u") as? String else null).takeIf { truthy(it) } ?: mint(bid, tmp)
                if (objs.containsKey(u)) err("BATCH", "$u exists already")
                val o = linkedMapOf<String, Any?>("kind" to kind, "r" to 0L, "at" to ll(p), "props" to LinkedHashMap<String, Any?>(),
                    "src" to arrayListOf<Any?>("batch:$bid"), "anchor" to op["at"])
                putProps(o, props)
                objs[u] = o
                tmps[tmp] = u
                return linkedMapOf("u" to u, "at_m" to ll(p))
            }
            "note" -> {
                val props = checkProps("note", linkedMapOf("text" to op["text"]))
                val tmp = checkTmp(st, if (truthy(op["tmp"])) op["tmp"] else "note$i", tmps)
                val p = whereTo(op["at"])
                val u = (if (!live) rin?.get("u") as? String else null).takeIf { truthy(it) } ?: mint(bid, tmp)
                if (objs.containsKey(u)) err("BATCH", "$u exists already")
                objs[u] = linkedMapOf<String, Any?>("kind" to "note", "r" to 0L, "at" to ll(p), "text" to props["text"],
                    "src" to arrayListOf<Any?>("batch:$bid"), "anchor" to op["at"])
                tmps[tmp] = u
                return linkedMapOf("u" to u, "at_m" to ll(p))
            }
            "move", "nudge" -> {
                val (oid, o) = target()
                if (truthy(o["deleted"])) err("STATE", "$oid is deleted")
                val at = pt(o["at"])
                val p: LongArray
                if (name == "move") p = whereTo(op["to"])
                else {
                    val q = (if (!live) basePoint(rin) else null) ?: run {
                        val v = dirVector(st, ctx, op["dir"], at, tmps)
                        val m = amountM(ctx, op["amount"])
                        Pt(at.e + v.e * m, at.n + v.n * m)
                    }
                    p = longArrayOf(rnd(q.e), rnd(q.n))
                    checkSite(st, p[0], p[1])
                }
                val d = hypot(p[0] - at.e, p[1] - at.n)
                if (live && d > rules.moveMaxM) err("TOO_FAR", "a move of ${d.toInt()} m (more than ${rules.moveMaxM.toInt()} m needs a confirmation)")
                o["at"] = ll(p)
                return linkedMapOf("id" to oid, "at_m" to ll(p))
            }
            "reshape_lift" -> {
                val (oid, o) = target()
                if (truthy(o["deleted"])) err("STATE", "$oid is deleted")
                val end = op["end"]
                if (end !in rules.enums.getValue("end")) err("PROP", "end $end")
                val p = whereTo(op["to"])
                val chain = liftChain(o)
                val rev = liftReversed(o, ctx.heights)
                val first = (end == "bottom") != rev                    // which end of the line order moves
                val a = if (first) chain[0] else chain.last()
                val q = if (first) chain.last() else chain[0]
                val moved = hypot(p[0] - a.e, p[1] - a.n)
                if (live && moved > rules.liftEndMoveMaxM) err("TOO_FAR", "a lift end moved ${moved.toInt()} m")
                val oldLen = hypot(a.e - q.e, a.n - q.n)
                val newLen = hypot(p[0] - q.e, p[1] - q.n)
                if (newLen < rules.liftEndsMinM) err("RANGE", "lift ends ${newLen.toInt()} m apart (at least ${rules.liftEndsMinM.toInt()} m)")
                if (oldLen > 0 && Math.abs(newLen / oldLen - 1.0) > rules.liftLenChangeMax) err("RANGE", "lift length changes too much")
                // a similarity around the fixed end q that takes the old end a to p (mid-stations follow)
                val k = cdiv(p[0] - q.e, p[1] - q.n, a.e - q.e, a.n - q.n)
                for (sec in o["sections"] as List<*>) {
                    val s = obj(sec)
                    val line = ArrayList<Any?>()
                    for (x in poly(s["line"])) {
                        val dr = x.e - q.e
                        val di = x.n - q.n
                        val zr = q.e + (dr * k[0] - di * k[1])
                        val zi = q.n + (dr * k[1] + di * k[0])
                        line.add(arrayListOf<Any?>(rnd(zr), rnd(zi)))
                    }
                    s["line"] = line
                    s["pylons"] = rules.pylonsAfterReshape
                }
                return linkedMapOf("id" to oid, "at_m" to ll(p))
            }
            "delete" -> {
                val (oid, o) = target()
                if (truthy(o["deleted"])) err("STATE", "$oid is deleted already")
                o["deleted"] = true
                deletedNow.add(oid)
                return linkedMapOf("id" to oid)
            }
            "restore" -> {
                val (oid, o) = target()
                if (!truthy(o["deleted"])) err("STATE", "$oid is not deleted")
                o.remove("deleted")
                return linkedMapOf("id" to oid)
            }
            "terrain", "clear_trees" -> {
                val r = op["radius_m"]
                val (lo, hi) = rules.ranges.getValue(if (name == "terrain") "terrain_radius_m" else "clear_trees_radius_m")
                if (!isNum(r) || !((r as Number).toDouble() in lo..hi)) err("RANGE", "radius_m $r not in $lo..$hi")
                val entry = linkedMapOf<String, Any?>("batch" to bid, "op" to i.toLong(), "kind" to name, "radius_m" to r)
                if (name == "terrain") {
                    val mode = op["mode"]
                    val dm = op["delta_m"]
                    if (mode !in rules.enums.getValue("terrain_mode")) err("PROP", "mode $mode")
                    val (dlo, dhi) = rules.ranges.getValue("terrain_delta_m")
                    if (!isNum(dm) || !((dm as Number).toDouble() in dlo..dhi)) err("RANGE", "delta_m $dm not in $dlo..$dhi")
                    entry["mode"] = mode
                    entry["delta_m"] = dm
                }
                val p = whereTo(op["at"])
                entry["at_m"] = ll(p)
                if (rules.notYetOps[name] == ctx.profile) err("NOT_YET", "$name is not applied on the ${ctx.profile} yet")
                (st.getOrPut("terrain") { ArrayList<Any?>() } as JList).add(entry)
                return linkedMapOf("at_m" to ll(p))
            }
            "revert" -> {
                // the target is any JSON value, as in ops.py (a number or a list just names no batch: UNKNOWN_ID)
                var tid: Any? = if (!live) rin?.get("target") else null
                if (!truthy(tid)) tid = revertTarget(op["batch"], layer)
                if (tid == null) err("UNKNOWN_ID", "nothing to revert")
                val b = layer.firstOrNull { DocJson.eq(it["batch"], tid) } ?: err("UNKNOWN_ID", "batch $tid is not in this layer")
                if (isRevertOnly(b)) err("KIND_OP", "a revert cannot be reverted")
                if (pyKey(tid) in revertedSet(layer)) err("STATE", "batch $tid is reverted already")
                return linkedMapOf("target" to tid)
            }
        }
        err("KIND_OP", "unknown op $name")
    }

    /** CPython complex division (a + bi) / (c + di). */
    private fun cdiv(a: Double, b: Double, c: Double, d: Double): DoubleArray {
        val ac = Math.abs(c)
        val ad = Math.abs(d)
        return if (ac >= ad) {
            if (ac == 0.0) doubleArrayOf(0.0, 0.0) else {
                val ratio = d / c
                val denom = c + d * ratio
                doubleArrayOf((a + b * ratio) / denom, (b - a * ratio) / denom)
            }
        } else {
            val ratio = c / d
            val denom = c * ratio + d
            doubleArrayOf((a * ratio + b) / denom, (b * ratio - a) / denom)
        }
    }

    private fun opsOf(b: Map<String, Any?>): List<Any?> = (b["ops"] as? List<*>) ?: emptyList<Any?>()

    fun isRevertOnly(b: Map<String, Any?>): Boolean {
        val ops = opsOf(b)
        return ops.isNotEmpty() && ops.all { lower((it as? Map<*, *>)?.get("op")) == "revert" }
    }

    /**
     * 'prev' = the latest earlier batch of the layer that is not reverted and not itself a revert. Any other truthy
     * ref is the target as it is (any JSON value, as ops.revert_target). [reverted] holds [pyKey]s.
     */
    fun revertTarget(ref: Any?, layer: List<Map<String, Any?>>, reverted: Set<Any?>? = null): Any? {
        if (truthy(ref) && ref != "prev") return ref
        val rv = reverted ?: revertedSet(layer)
        for (b in layer.asReversed()) if (pyKey(b["batch"]) !in rv && !isRevertOnly(b)) return b["batch"]
        return null
    }

    /** The batch ids the layer's reverts name, as [pyKey]s (so 5, 5.0 and true/1 meet as in a Python set). */
    fun revertedSet(layer: List<Map<String, Any?>>): Set<Any?> {
        val out = LinkedHashSet<Any?>()
        layer.forEachIndexed { n, b ->
            opsOf(b).forEachIndexed { k, o ->
                if (lower((o as? Map<*, *>)?.get("op")) == "revert") {
                    val res = b["res"] as? List<*>
                    val t = res?.getOrNull(k)?.let { (it as? Map<*, *>)?.get("target") }
                    out.add(pyKey(if (truthy(t)) t else revertTarget((o as Map<*, *>)["batch"], layer.subList(0, n), out)))
                }
            }
        }
        out.remove(null)                                         // as ops.py: None is in the set until the end
        return out
    }

    /** Validate and apply one batch on a copy of st (all or nothing). live: a new batch; else a stored one being replayed. */
    fun applyBatch(st: JMap, batch: Map<String, Any?>, ctx: DocCtx, layer: List<Map<String, Any?>> = emptyList(), live: Boolean = true): BatchResult {
        val ops = opsOf(batch)
        if (ops.size > rules.maxOps) return BatchResult(st, null, listOf(DocError("BATCH", null, "${ops.size} ops (at most ${rules.maxOps})")), emptyList())
        val nrev = ops.count { it is Map<*, *> && lower(it["op"]) == "revert" }
        if (nrev > rules.maxRevert) return BatchResult(st, null, listOf(DocError("BATCH", null, "more than one revert")), emptyList())
        if (nrev > 0 && ops.size > 1 && rules.revertAlone) return BatchResult(st, null, listOf(DocError("BATCH", null, "a revert goes alone in its batch")), emptyList())
        if (ops.any { it !is Map<*, *> }) return BatchResult(st, null, listOf(DocError("SCHEMA", null, "an op is not an object")), emptyList())
        val rev = (st["rev"] as? Number)?.toLong() ?: 1L
        val rebase = ((batch["base_rev"] as? Number)?.toLong() ?: rev) < rev
        // all or nothing without copying the whole doc: a fresh objects map and terrain list; target() copies an object before changing it
        val work = LinkedHashMap(st)
        work["objects"] = LinkedHashMap(objects(st))
        (st["terrain"] as? List<*>)?.let { work["terrain"] = ArrayList(it) }
        val tmps = HashMap<String, String>()
        val res = ArrayList<Any?>()
        val deletedNow = HashSet<String>()
        val rins = (batch["res"] as? List<*>) ?: emptyList<Any?>()
        val bid: Any? = if (truthy(batch["batch"])) batch["batch"] else "nobatch"
        val errors = ArrayList<DocError>()
        val orphans = ArrayList<Orphan>()
        ops.forEachIndexed { i, raw ->
            val op = try { normOp(raw as Map<String, Any?>) } catch (e: RuntimeException) {
                errors.add(DocError("SCHEMA", i, "malformed op: $e")); return@forEachIndexed       // ops.py raises here
            }
            val rin = rins.getOrNull(i) as? Map<String, Any?>
            try {
                res.add(applyOp(work, op, i, ctx, tmps, bid, rin, live, deletedNow, layer))
            } catch (e: Exception) {
                // a malformed stored value (res at_m ["x", 0], an op field of the wrong type...): ops.py raises a Python
                // exception there and stops; here only this batch is refused, so one bad batch cannot stop the fold
                if (e !is OpError) { errors.add(DocError("SCHEMA", i, "malformed op or res: $e")); return@forEachIndexed }
                // a stored batch whose target went away or changed state under it: that op is an orphan
                val replayOrphan = !live && e.code in rules.replayOrphanCodes
                if ((replayOrphan || e.code == "UNKNOWN_ID" && rebase) && op["op"] != "revert") {
                    orphans.add(Orphan(bid, i, e.code, e.msg))
                    res.add(null)
                } else errors.add(DocError(e.code, i, e.msg))
            }
        }
        if (errors.isNotEmpty()) return BatchResult(st, null, errors, emptyList())
        val out = LinkedHashMap<String, Any?>(batch)
        out["res"] = res
        return BatchResult(work, out, emptyList(), orphans)
    }

    /** effective = fold(L1, L2 crowd batches in server order, L3 personal batches in device seq). Pure. */
    fun fold(base: Map<String, Any?>, crowd: List<Map<String, Any?>> = emptyList(), personal: List<Map<String, Any?>> = emptyList(), ctx: DocCtx): Pair<JMap, FoldReport> {
        var st: JMap = DocJson.deepCopy(base) as JMap
        if (!st.containsKey("terrain")) st["terrain"] = ArrayList<Any?>()
        val rep = FoldReport()
        val seen = HashSet<Any?>()                             // pyKeys, as a Python set
        for ((name, layer) in listOf("crowd" to crowd, "personal" to personal)) {
            val rv = revertedSet(layer)
            layer.forEachIndexed { n, b ->
                val id = b["batch"]
                if (pyKey(id) in seen) {                              // ids mint u: ids and name revert targets
                    rep.rejected.add(Rejected(id, name, listOf(DocError("BATCH", null, "duplicate batch id"))))
                    return@forEachIndexed
                }
                seen.add(pyKey(id))
                if (pyKey(id) in rv) { rep.reverted.add(id); return@forEachIndexed }
                val r = applyBatch(st, b, ctx, layer.subList(0, n), live = false)
                if (r.errors.isNotEmpty()) { rep.rejected.add(Rejected(id, name, r.errors)); return@forEachIndexed }
                st = r.state
                rep.applied.add(id)
                for (o in r.orphans) { o.layer = name; rep.orphans.add(o) }
            }
        }
        return st to rep
    }

    // ---------------------------------------------------------------- diff

    fun flatProps(o: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (k in rules.topLevelProps) if (o.containsKey(k)) out[k] = o[k]
        for ((k, v) in (o["props"] as? Map<String, Any?>) ?: emptyMap()) {
            if (k == "station" && v is Map<*, *>) for ((kk, vv) in v) out["station.$kk"] = vv else out[k] = v
        }
        for (s in (o["segs"] as? List<*>) ?: emptyList<Any?>()) {        // per-segment grade overrides belong to grade
            val m = obj(s)
            if (m.containsKey("grade")) out["grade@${m["id"]}"] = m["grade"]
        }
        return out
    }

    private fun geomSig(o: Map<String, Any?>): String {
        fun lines(k: String) = ((o[k] as? List<*>) ?: emptyList<Any?>()).map { (it as Map<*, *>)["line"] }
        return DocJson.canonical(listOf(o["at"], lines("sections"), lines("segs"), o["line"]))
    }

    /** Content hash of an object (canonical JSON; equal text = equal content). */
    fun objHash(o: Any?): String = DocJson.canonical(o)

    /** Changed ids by class (an id can be in several). */
    fun diff(prev: Map<String, Any?>, new: Map<String, Any?>): Map<String, List<String>> {
        val out = CLASSES.associateWith { sortedSetOf<String>() }
        val po = objects(prev)
        val no = objects(new)
        fun alive(o: Map<String, Any?>?) = o != null && !truthy(o["deleted"]) && !truthy(o["gone"])
        for (oid in (po.keys + no.keys).toSortedSet()) {
            val a = po[oid] as Map<String, Any?>?
            val b = no[oid] as Map<String, Any?>?
            if (a != null && b != null && (a === b || a == b)) continue   // strict structural equality = equal canonical text (1 != 1.0)
            val aa = alive(a)
            val bb = alive(b)
            if (a == null || b == null) {                       // an overlay object that appears or goes away
                if (bb) out.getValue("NEW").add(oid)
                if (aa) out.getValue("HIDE").add(oid)
                continue
            }
            if (aa != bb) out.getValue(if (bb && oid.startsWith("u:")) "NEW" else "HIDE").add(oid)   // delete / restore
            if (geomSig(a) != geomSig(b)) out.getValue("GEOM").add(oid)
            val fa = flatProps(a)
            val fb = flatProps(b)
            for (k in fa.keys + fb.keys) {
                if (!DocJson.eq(fa[k], fb[k])) {
                    val kk = if (k.startsWith("grade@")) "grade" else k
                    out.getValue(if (kk in rules.propsLive) "PROPS_LIVE" else "PROPS_REBUILD").add(oid)
                }
            }
        }
        fun tk(st: Map<String, Any?>) = ((st["terrain"] as? List<*>) ?: emptyList<Any?>()).map { (it as Map<*, *>).let { t -> "terrain:${t["batch"]}/${t["op"]}" } }.toSet()
        val ta = tk(prev)
        val tb = tk(new)
        out.getValue("TERRAIN").addAll((ta - tb) + (tb - ta))
        return out.mapValues { it.value.toList() }
    }

    // ---------------------------------------------------------------- batches from the model, propose

    /** The model's response -> (batch envelope or null for an ask, errors). */
    fun batchFromResponse(resp: Map<String, Any?>, site: String, baseRev: Long, batchId: String, meta: Map<String, Any?> = emptyMap()): Pair<JMap?, List<DocError>> {
        val errs = schemaErrors(resp, opsSchema) + textErrors(resp)
        if (errs.isNotEmpty()) return null to errs.map { DocError("SCHEMA", null, it) }
        if (resp["ask"] != null) {
            if (truthy(resp["ops"])) return null to listOf(DocError("BATCH", null, "ask with ops"))
            return null to emptyList()
        }
        val b = linkedMapOf<String, Any?>("v" to 1L, "batch" to batchId, "site" to site, "base_rev" to baseRev, "ops" to resp["ops"])
        for (k in listOf("device", "seq", "t", "via", "req", "because")) if (meta[k] != null) b[k] = meta[k]
        return b to emptyList()
    }

    /** A new personal batch: resolve and validate it on the current effective doc, then fold again with it. */
    fun propose(base: Map<String, Any?>, crowd: List<Map<String, Any?>>, personal: List<Map<String, Any?>>, batch: Map<String, Any?>, ctx: DocCtx): Proposal {
        val (prev, rep0) = fold(base, crowd, personal, ctx)
        val berr = schemaErrors(batch, batchSchema) + textErrors(batch)
        if (berr.isEmpty() && (crowd + personal).any { it["batch"] == batch["batch"] })
            return Proposal(false, listOf(DocError("BATCH", null, "batch id ${batch["batch"]} is used already")), prev, rep0)
        if (berr.isNotEmpty()) return Proposal(false, berr.map { DocError("SCHEMA", null, it) }, prev, rep0)
        val r = applyBatch(prev, batch, ctx, personal, live = true)
        if (r.errors.isNotEmpty()) return Proposal(false, r.errors, prev, rep0)
        val (eff, rep) = fold(base, crowd, personal + listOf(r.resolved!!), ctx)
        val hasRevert = opsOf(batch).any { lower((it as? Map<*, *>)?.get("op")) == "revert" }
        return Proposal(true, emptyList(), prev, rep0, r.resolved, eff, diff(prev, eff), r.orphans, rep,
            if (hasRevert) null else objHash(r.state) == objHash(eff))
    }
}
