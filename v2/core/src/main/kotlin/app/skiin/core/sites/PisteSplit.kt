package app.skiin.core.sites

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.floor
import kotlin.math.hypot

/**
 * "המסלולים לפי צבע" of "מידע על אתר" (spec 07): how the length of a site's pistes divides between the colours.
 * The lengths are in any one unit (metres from the map, km from a server); only their shares are shown.
 * [verified] is false until the server approved the split: the page then says "החלוקה עוד לא אומתה".
 */
class PisteSplit(val green: Double, val blue: Double, val red: Double, val black: Double, val verified: Boolean) {
    /** The length of one colour; 0 for a grade that is not a piste colour. */
    fun of(grade: Grade): Double = when (grade) {
        Grade.GREEN -> green
        Grade.BLUE -> blue
        Grade.RED -> red
        Grade.BLACK -> black
        Grade.LINK, Grade.OTHER -> 0.0
    }

    /**
     * The colours the site has, easiest first, each with its whole percent. The percents add up to 100 (the
     * remainders go to the largest fractions), and a colour the site has is never written as 0.
     */
    fun shares(): List<Pair<Grade, Int>> {
        val have = COLOURS.filter { of(it) > 0.0 }
        val total = have.sumOf { of(it) }
        if (total <= 0.0) return emptyList()
        val exact = have.map { of(it) * 100.0 / total }
        val whole = exact.map { floor(it).toInt() }.toIntArray()
        // the biggest fraction first; on a tie the easier colour
        val order = exact.indices.sortedByDescending { exact[it] - whole[it] }
        var left = 100 - whole.sum()
        for (i in order) {
            if (left <= 0) break
            whole[i]++
            left--
        }
        // a sliver of a colour is still a colour of the site: 1%, taken from the biggest
        for (i in whole.indices) {
            if (whole[i] > 0) continue
            val big = whole.indices.maxByOrNull { whole[it] } ?: break
            if (whole[big] <= 1) break
            whole[big]--
            whole[i] = 1
        }
        return have.mapIndexed { i, g -> g to whole[i] }
    }

    companion object {
        /** The piste colours, easiest first. Connectors and ungraded runs are not part of the split. */
        val COLOURS = listOf(Grade.GREEN, Grade.BLUE, Grade.RED, Grade.BLACK)

        /**
         * A split of the four lengths, or null when there is none ("אם אין חלוקה כלל, הפס והמקרא לא מוצגים"):
         * nothing above 0. A negative or broken length counts as 0.
         */
        fun of(green: Double, blue: Double, red: Double, black: Double, verified: Boolean): PisteSplit? {
            fun ok(v: Double) = if (v.isNaN() || v.isInfinite() || v < 0.0) 0.0 else v
            val s = PisteSplit(ok(green), ok(blue), ok(red), ok(black), verified)
            return if (s.green + s.blue + s.red + s.black > 0.0) s else null
        }

        /**
         * The split measured on the site's map: the length of every graded run, closed ones too (closed today is
         * not a smaller site). It is never [verified]: nobody approved it. Null for a map without a graded run.
         */
        fun of(doc: SiteDoc): PisteSplit? {
            val m = DoubleArray(COLOURS.size)
            for (r in doc.runs) {
                val i = COLOURS.indexOf(r.grade)
                if (i >= 0) m[i] += lengthM(r)
            }
            return of(m[0], m[1], m[2], m[3], verified = false)
        }

        /** What the page shows: the server's split when it has one, else the one measured on the phone's map. */
        fun pick(server: PisteSplit?, map: PisteSplit?): PisteSplit? = server ?: map

        /** The length of a run along its lines, metres. */
        fun lengthM(run: Run): Double {
            var sum = 0.0
            for (l in run.lines) {
                var i = 2
                while (i + 1 < l.xy.size) {
                    sum += hypot((l.xy[i] - l.xy[i - 2]).toDouble(), (l.xy[i + 1] - l.xy[i - 1]).toDouble())
                    i += 2
                }
            }
            return sum
        }
    }
}
