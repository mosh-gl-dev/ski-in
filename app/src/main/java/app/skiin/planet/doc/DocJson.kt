package app.skiin.planet.doc

/**
 * The only place that touches a JSON library (org.json: on Android at runtime, testImplementation on the JVM).
 * Everything else in planet/doc works on plain Kotlin trees: MutableMap<String, Any?> (insertion ordered),
 * MutableList<Any?>, String, Long (JSON integers), Double (JSON numbers with '.', 'e'), Boolean, null.
 * Swap parse() for kotlinx-serialization when this package moves to a KMP module.
 */
typealias JMap = MutableMap<String, Any?>
typealias JList = MutableList<Any?>

object DocJson {

    fun parse(text: String): Any? = conv(org.json.JSONTokener(text).nextValue())

    @Suppress("UNCHECKED_CAST")
    fun parseObj(text: String): JMap = parse(text) as? JMap ?: throw IllegalArgumentException("not a JSON object")

    private fun conv(v: Any?): Any? = when {
        v == null || v == org.json.JSONObject.NULL -> null
        v is org.json.JSONObject -> {
            val m = LinkedHashMap<String, Any?>()
            val it = v.keys()
            while (it.hasNext()) {
                val k = it.next()
                m[k] = conv(v.opt(k))
            }
            m
        }
        v is org.json.JSONArray -> ArrayList<Any?>(v.length()).also { l -> for (i in 0 until v.length()) l.add(conv(v.opt(i))) }
        v is Int || v is Long || v is Short || v is Byte || v is java.math.BigInteger -> (v as Number).toLong()
        v is Number -> v.toDouble()
        else -> v
    }

    /** Deterministic text (sorted keys, compact): the content hash of an object and the geometry signature. */
    fun canonical(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Long, is Int -> sb.append(v)
            is Double -> sb.append(if (v.isFinite()) v.toString() else "NaN")
            is Number -> sb.append(v.toDouble())
            is String -> {
                sb.append('"')
                for (c in v) when {
                    c == '"' -> sb.append("\\\"")
                    c == '\\' -> sb.append("\\\\")
                    c < ' ' -> sb.append("\\u%04x".format(c.code))
                    else -> sb.append(c)
                }
                sb.append('"')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for (k in v.keys.map { it.toString() }.sorted()) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, k)
                    sb.append(':')
                    write(sb, v[k])
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { i, x -> if (i > 0) sb.append(','); write(sb, x) }
                sb.append(']')
            }
            else -> write(sb, v.toString())
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> deepCopy(v: T): T = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> for ((k, x) in v) m[k as String] = deepCopy(x) } as T
        is List<*> -> ArrayList<Any?>(v.size).also { l -> for (x in v) l.add(deepCopy(x)) } as T
        else -> v
    }

    /** Python ==: numbers compare by value (1 == 1.0), containers deeply. */
    fun eq(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.all { (k, x) -> b.containsKey(k) && eq(x, b[k]) }
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { eq(a[it], b[it]) }
        else -> a == b
    }

    /** Python truthiness. */
    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }
}
