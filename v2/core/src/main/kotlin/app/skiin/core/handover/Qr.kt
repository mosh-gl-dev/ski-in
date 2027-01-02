package app.skiin.core.handover

/**
 * A QR code as a square of dark and light modules, without the quiet zone (draw 4 light modules round it).
 * [get] takes the column [x] and the row [y], both from 0 at the top left.
 */
class QrMatrix(val version: Int, val size: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = dark[y * size + x]

    /** The rows as text, '#' for a dark module and '.' for a light one: for tests and for reading by eye. */
    fun rows(): List<String> = (0 until size).map { y -> String(CharArray(size) { x -> if (this[x, y]) '#' else '.' }) }
}

/**
 * A small QR encoder for the transfer code of "העברה לטלפון חדש" (spec 11): the address `skiin://move?code=<8 digits>`
 * is 26 characters. Byte mode only, versions 1 to 3 (21 to 29 modules), error correction L or M; in these versions
 * the data is one block, so nothing is interleaved. ISO/IEC 18004. No library on the classpath encodes QR.
 */
object Qr {
    enum class Level(internal val formatBits: Int, internal val dataBytes: IntArray, internal val eccBytes: IntArray) {
        /** Restores about 7% of the code. */
        L(1, intArrayOf(19, 34, 55), intArrayOf(7, 10, 15)),
        /** Restores about 15% of the code. */
        M(0, intArrayOf(16, 28, 44), intArrayOf(10, 16, 26)),
    }

    const val MAX_VERSION = 3

    /** How many bytes of text fit in [version] (1 to 3) at [level]: the data bytes less the mode and the count. */
    fun capacity(version: Int, level: Level): Int = level.dataBytes[version - 1] - 2

    /**
     * The code of [text] (as UTF-8) in the smallest version that holds it. [mask] 0 to 7 forces a mask pattern;
     * null picks the one with the lowest penalty, as the standard asks. Throws [IllegalArgumentException] when the
     * text is longer than version 3 holds (53 bytes at L, 42 at M).
     */
    fun encode(text: String, level: Level = Level.M, mask: Int? = null): QrMatrix {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..MAX_VERSION).firstOrNull { bytes.size <= capacity(it, level) }
            ?: throw IllegalArgumentException("too long for a version $MAX_VERSION code: ${bytes.size} bytes")
        require(mask == null || mask in 0..7) { "mask $mask" }
        val data = dataBytes(bytes, level.dataBytes[version - 1])
        val all = data + errorBytes(data, level.eccBytes[version - 1])
        val size = 17 + 4 * version
        val dark = BooleanArray(size * size)
        val fixed = BooleanArray(size * size)          // the modules that are not data: patterns and format
        drawFixed(version, size, dark, fixed)
        drawData(size, dark, fixed, all)
        var best = mask ?: 0
        if (mask == null) {
            var low = Int.MAX_VALUE
            for (m in 0..7) {
                val tryOut = dark.copyOf()
                applyMask(size, tryOut, fixed, m)
                drawFormat(size, tryOut, level, m)
                val p = penalty(size, tryOut)
                if (p < low) {
                    low = p
                    best = m
                }
            }
        }
        applyMask(size, dark, fixed, best)
        drawFormat(size, dark, level, best)
        return QrMatrix(version, size, dark)
    }

    /** Mode (byte), count, the bytes, the terminator, and the padding up to [total] bytes. */
    private fun dataBytes(bytes: ByteArray, total: Int): IntArray {
        val bits = ArrayList<Boolean>(total * 8)
        fun put(value: Int, n: Int) {
            for (i in n - 1 downTo 0) bits.add((value ushr i) and 1 == 1)
        }
        put(4, 4)                                      // byte mode
        put(bytes.size, 8)                             // the count is 8 bits in versions 1 to 9
        for (b in bytes) put(b.toInt() and 0xFF, 8)
        put(0, minOf(4, total * 8 - bits.size))        // the terminator
        while (bits.size % 8 != 0) bits.add(false)
        var pad = 0xEC
        while (bits.size < total * 8) {
            put(pad, 8)
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }
        return IntArray(total) { i -> (0 until 8).fold(0) { acc, b -> (acc shl 1) or (if (bits[i * 8 + b]) 1 else 0) } }
    }

    // ------------------------------------------------------------------ Reed-Solomon over GF(256), polynomial 0x11D

    private fun mul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    /** The [n] error correction bytes of [data]: the remainder of its division by the generator of degree [n]. */
    internal fun errorBytes(data: IntArray, n: Int): IntArray {
        // the generator (x - a^0)(x - a^1)...(x - a^(n-1)), without its leading 1
        val gen = IntArray(n)
        gen[n - 1] = 1
        var root = 1
        for (i in 0 until n) {
            for (j in 0 until n) {
                gen[j] = mul(gen[j], root)
                if (j + 1 < n) gen[j] = gen[j] xor gen[j + 1]
            }
            root = mul(root, 2)
        }
        val rem = IntArray(n)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, n - 1)
            rem[n - 1] = 0
            for (j in 0 until n) rem[j] = rem[j] xor mul(gen[j], factor)
        }
        return rem
    }

    // ------------------------------------------------------------------ the fixed patterns

    private fun drawFixed(version: Int, size: Int, dark: BooleanArray, fixed: BooleanArray) {
        fun set(x: Int, y: Int, on: Boolean) {
            dark[y * size + x] = on
            fixed[y * size + x] = true
        }
        // the timing lines
        for (i in 0 until size) {
            set(6, i, i % 2 == 0)
            set(i, 6, i % 2 == 0)
        }
        // the three finders with their light separators
        for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val ring = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                set(x, y, ring != 2 && ring != 4)
            }
        }
        // the one alignment pattern of versions 2 and 3
        if (version >= 2) {
            val c = size - 7
            for (dy in -2..2) for (dx in -2..2) set(c + dx, c + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
        }
        // room for the format bits (written after the mask is known), and the module that is always dark
        for (i in 0..8) {
            if (i != 6) {
                set(8, i, false)
                set(i, 8, false)
            }
        }
        for (i in 0..7) {
            set(size - 1 - i, 8, false)
            set(8, size - 1 - i, false)
        }
        set(8, size - 8, true)
    }

    /** The 15 format bits (level and mask, with their BCH code) in their two places. */
    private fun drawFormat(size: Int, dark: BooleanArray, level: Level, mask: Int) {
        val data = (level.formatBits shl 3) or mask
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        val bits = ((data shl 10) or rem) xor 0x5412
        fun bit(i: Int) = (bits ushr i) and 1 == 1
        fun set(x: Int, y: Int, on: Boolean) {
            dark[y * size + x] = on
        }
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6))
        set(8, 8, bit(7))
        set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))
        for (i in 0..7) set(size - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true)
    }

    // ------------------------------------------------------------------ the data and its mask

    /** The bytes in the zigzag of column pairs from the bottom right; modules left over stay light. */
    private fun drawData(size: Int, dark: BooleanArray, fixed: BooleanArray, bytes: IntArray) {
        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5                  // the column of the timing line is skipped
            for (step in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val up = ((right + 1) and 2) == 0
                    val y = if (up) size - 1 - step else step
                    if (!fixed[y * size + x] && i < bytes.size * 8) {
                        dark[y * size + x] = (bytes[i ushr 3] ushr (7 - (i and 7))) and 1 == 1
                        i++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(size: Int, dark: BooleanArray, fixed: BooleanArray, mask: Int) {
        for (y in 0 until size) for (x in 0 until size) {
            if (fixed[y * size + x]) continue
            val flip = when (mask) {
                0 -> (x + y) % 2 == 0
                1 -> y % 2 == 0
                2 -> x % 3 == 0
                3 -> (x + y) % 3 == 0
                4 -> (x / 3 + y / 2) % 2 == 0
                5 -> x * y % 2 + x * y % 3 == 0
                6 -> (x * y % 2 + x * y % 3) % 2 == 0
                else -> ((x + y) % 2 + x * y % 3) % 2 == 0
            }
            if (flip) dark[y * size + x] = !dark[y * size + x]
        }
    }

    /** The penalty of a masked code, by the four rules of the standard: the lower, the easier to read. */
    internal fun penalty(size: Int, dark: BooleanArray): Int {
        var result = 0
        fun at(x: Int, y: Int) = dark[y * size + x]
        // rule 1 (runs of 5 or more of one colour) and rule 3 (a pattern like a finder), along rows then columns
        for (pass in 0..1) {
            for (a in 0 until size) {
                var runColor = false
                var run = 0
                val history = IntArray(7)
                fun add(len: Int) {
                    var r = len
                    if (history[0] == 0) r += size      // light border before the first run
                    System.arraycopy(history, 0, history, 1, 6)
                    history[0] = r
                }
                fun finders(): Int {
                    val n = history[1]
                    val core = n > 0 && history[2] == n && history[3] == n * 3 && history[4] == n && history[5] == n
                    return (if (core && history[0] >= n * 4 && history[6] >= n) 1 else 0) +
                        (if (core && history[6] >= n * 4 && history[0] >= n) 1 else 0)
                }
                for (b in 0 until size) {
                    val c = if (pass == 0) at(b, a) else at(a, b)
                    if (c == runColor) {
                        run++
                        if (run == 5) result += 3 else if (run > 5) result++
                    } else {
                        add(run)
                        if (!runColor) result += finders() * 40
                        runColor = c
                        run = 1
                    }
                }
                // the end of the line: a dark run is closed, then the light border after it is counted
                var last = run
                if (runColor) {
                    add(last)
                    last = 0
                }
                add(last + size)
                result += finders() * 40
            }
        }
        // rule 2: blocks of 2 x 2 of one colour
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = at(x, y)
            if (c == at(x + 1, y) && c == at(x, y + 1) && c == at(x + 1, y + 1)) result += 3
        }
        // rule 4: how far the share of dark modules is from a half
        val total = size * size
        val darkCount = dark.count { it }
        val k = (kotlin.math.abs(darkCount * 20 - total * 10) + total - 1) / total - 1
        result += k * 10
        return result
    }
}
