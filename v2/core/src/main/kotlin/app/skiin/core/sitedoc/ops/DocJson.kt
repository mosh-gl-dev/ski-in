package app.skiin.core.sitedoc.ops

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

/**
 * The only place in the ops package that touches a JSON library (kotlinx-serialization, tree API only).
 * Everything else works on plain Kotlin trees, the same model as the first app's port and as Python json:
 * MutableMap<String, Any?> (LinkedHashMap, insertion ordered), MutableList<Any?> (ArrayList), String, Boolean, null,
 * Long for JSON integers (BigInteger when it does not fit, Python ints have no limit), Double for JSON numbers with
 * '.', 'e' or 'E' (and NaN / Infinity / -Infinity, which Python json also reads).
 */
typealias JMap = MutableMap<String, Any?>
typealias JList = MutableList<Any?>

object DocJson {

    private val numRe = Regex("^-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?$")

    /**
     * Nesting deeper than this is refused. CPython 3.12 json.loads raises RecursionError above 1497 levels (measured);
     * kotlinx would accept up to about 5000 and then throw StackOverflowError, a java.lang.Error that `catch
     * (Exception)` does not catch.
     */
    const val MAX_DEPTH = 1497

    /**
     * Python json.loads(text) (strict): also refuses raw control characters U+0000..U+001F inside strings and
     * nesting deeper than [MAX_DEPTH], which kotlinx alone accepts. Throws IllegalArgumentException (or a kotlinx
     * SerializationException) for text Python refuses.
     */
    fun parse(text: String): Any? {
        precheck(text)
        return conv(Json.parseToJsonElement(text))
    }

    /** The two json.loads rules kotlinx does not have: no raw control characters in strings, bounded nesting. */
    private fun precheck(text: String) {
        var inStr = false
        var depth = 0
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (inStr) {
                when {
                    c == '\\' -> i++
                    c == '"' -> inStr = false
                    c < ' ' -> throw IllegalArgumentException("Invalid control character U+%04X at %d".format(c.code, i))
                }
            } else when (c) {
                '"' -> inStr = true
                '[', '{' -> if (++depth > MAX_DEPTH) throw IllegalArgumentException("JSON nested deeper than $MAX_DEPTH levels")
                ']', '}' -> depth--
            }
            i++
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObj(text: String): JMap = parse(text) as? JMap ?: throw IllegalArgumentException("not a JSON object")

    private fun conv(v: JsonElement): Any? = when (v) {
        is JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>(v.size * 2).also { m -> for ((k, x) in v) m[k] = conv(x) }
        is JsonArray -> ArrayList<Any?>(v.size).also { l -> for (x in v) l.add(conv(x)) }
        is JsonPrimitive -> if (v.isString) v.content else literal(v.content)
    }

    /** An unquoted JSON literal, read as Python json reads it. */
    private fun literal(s: String): Any? = when (s) {
        "true" -> true
        "false" -> false
        "null" -> null
        "NaN" -> Double.NaN
        "Infinity" -> Double.POSITIVE_INFINITY
        "-Infinity" -> Double.NEGATIVE_INFINITY
        else -> {
            if (!numRe.matches(s)) throw IllegalArgumentException("not a JSON value: ${s.take(40)}")
            if (s.indexOf('.') >= 0 || s.indexOf('e') >= 0 || s.indexOf('E') >= 0) s.toDouble()   // 1e400 -> Infinity, as Python
            else s.toLongOrNull() ?: BigInteger(s)
        }
    }

    /** Deterministic text (sorted keys, compact): the content hash of an object and the geometry signature. */
    fun canonical(v: Any?): String = StringBuilder().also { write(it, v, sorted = true) }.toString()

    /**
     * Plain JSON text in insertion order (for the render parser and storage). Non-finite numbers are written as
     * Python json writes them (NaN, Infinity, -Infinity).
     */
    fun stringify(v: Any?): String = StringBuilder().also { write(it, v, sorted = false) }.toString()

    private fun write(sb: StringBuilder, v: Any?, sorted: Boolean) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Long, is Int -> sb.append(v)
            is BigInteger -> sb.append(v.toString())
            is Double -> sb.append(
                when {
                    v.isFinite() -> v.toString()
                    v.isNaN() -> "NaN"                       // canonical too: Python json keeps the three apart
                    v > 0 -> "Infinity"
                    else -> "-Infinity"
                },
            )
            is Number -> write(sb, v.toDouble(), sorted)
            is String -> str(sb, v)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                val keys = v.keys.map { it.toString() }
                for (k in if (sorted) keys.sorted() else keys) {
                    if (!first) sb.append(',')
                    first = false
                    str(sb, k)
                    sb.append(':')
                    write(sb, v[k], sorted)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { i, x -> if (i > 0) sb.append(','); write(sb, x, sorted) }
                sb.append(']')
            }
            else -> str(sb, v.toString())
        }
    }

    private fun str(sb: StringBuilder, v: String) {
        sb.append('"')
        for (c in v) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> deepCopy(v: T): T = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> for ((k, x) in v) m[k as String] = deepCopy(x) } as T
        is List<*> -> ArrayList<Any?>(v.size).also { l -> for (x in v) l.add(deepCopy(x)) } as T
        else -> v
    }

    /**
     * Python ==: numbers compare exactly by value (1 == 1.0, 2**63 != 2.0**63 + 1), bool is an int (True == 1,
     * False == 0.0, so the schema's "v": const 1 takes true, as in ops.py), containers deeply.
     */
    fun eq(a: Any?, b: Any?): Boolean = when {
        a is Boolean && b is Boolean -> a == b
        (a is Number || a is Boolean) && (b is Number || b is Boolean) -> numEq(pyNum(a), pyNum(b))
        a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.all { (k, x) -> b.containsKey(k) && eq(x, b[k]) }
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { eq(a[it], b[it]) }
        else -> a == b
    }

    /** bool -> 0/1 (Python bool is an int), Int -> Long; other numbers as they are. */
    private fun pyNum(v: Any?): Number = when (v) {
        is Boolean -> if (v) 1L else 0L
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Byte -> v.toLong()
        is Float -> v.toDouble()
        else -> v as Number
    }

    private fun numEq(x: Number, y: Number): Boolean {
        if (x is Long && y is Long) return x == y
        if (x is Double && y is Double) return x == y
        if (x is Double || y is Double) {                          // float vs int: exact, as Python
            val d = (if (x is Double) x else y).toDouble()
            val i = if (x is Double) y else x
            if (!d.isFinite()) return false
            return java.math.BigDecimal(d).compareTo(java.math.BigDecimal(big(i))) == 0
        }
        return big(x) == big(y)
    }

    private fun big(v: Number): BigInteger = if (v is BigInteger) v else BigInteger.valueOf(v.toLong())

    /** Python truthiness. */
    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is BigInteger -> v.signum() != 0
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }
}
