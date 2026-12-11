package app.skiin.viewer

import java.util.Random
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Desk benchmark for the terrain pipeline (debuggable builds only, started over adb - see
 * Viewer3DActivity.registerDebugCamera). It never touches the database: synthetic 1 Hz fixes of a
 * few skiers riding lifts and skiing pistes all over a big resort are fed straight into a private
 * [HeightField], exactly the way [PointLoader] feeds real rows.
 */
internal object TerrainStress {

    private class Lift(val bx: Float, val by: Float, val tx: Float, val ty: Float)

    /** @return a grid holding [points] fixes spread over about [sizeM] x [sizeM] metres. */
    fun fill(points: Int, sizeM: Float): HeightField {
        val hf = HeightField()
        val rnd = Random(7L)
        val half = sizeM / 2f
        // a handful of summits
        val peaks = FloatArray(5 * 3)
        for (i in 0 until 5) {
            peaks[i * 3] = (rnd.nextFloat() * 2f - 1f) * half * 0.6f
            peaks[i * 3 + 1] = (rnd.nextFloat() * 2f - 1f) * half * 0.6f
            peaks[i * 3 + 2] = 500f + rnd.nextFloat() * 600f
        }

        fun z(x: Float, y: Float): Float {
            var h = 1500f + 30f * sin(x / 400f) * sin(y / 330f)
            for (i in 0 until 5) {
                val d = hypot(x - peaks[i * 3], y - peaks[i * 3 + 1]) / (sizeM * 0.22f)
                h += peaks[i * 3 + 2] * exp(-d * d)
            }
            return h
        }

        val lifts = ArrayList<Lift>()
        while (lifts.size < 60) {
            val bx = (rnd.nextFloat() * 2f - 1f) * half
            val by = (rnd.nextFloat() * 2f - 1f) * half
            // towards the nearest summit
            var best = Float.MAX_VALUE
            var px = 0f
            var py = 0f
            for (i in 0 until 5) {
                val d = hypot(bx - peaks[i * 3], by - peaks[i * 3 + 1])
                if (d < best) {
                    best = d
                    px = peaks[i * 3]
                    py = peaks[i * 3 + 1]
                }
            }
            if (best < 600f) continue
            val len = 700f + rnd.nextFloat() * 1300f
            val f = minOf(0.9f, len / best)
            lifts.add(Lift(bx, by, bx + (px - bx) * f, by + (py - by) * f))
        }

        val skiers = 8
        val per = max(1, points / skiers)
        for (s in 0 until skiers) {
            var t = 1_700_000_000_000L + s * 7L
            var n = 0
            var lift = lifts[rnd.nextInt(lifts.size)]
            while (n < per) {
                // ride up at 5 m/s
                val len = hypot(lift.tx - lift.bx, lift.ty - lift.by)
                var d = 0f
                while (d < len && n < per) {
                    val u = d / len
                    val x = lift.bx + (lift.tx - lift.bx) * u + rnd.nextGaussian().toFloat() * 1.5f
                    val y = lift.by + (lift.ty - lift.by) * u + rnd.nextGaussian().toFloat() * 1.5f
                    hf.addFix(s, x, y, z(x, y) + 8f + rnd.nextGaussian().toFloat(), t, 4f)
                    t += 1000L
                    n++
                    d += 5f
                }
                // ski to the base of some lift not too far away
                var next = lifts[rnd.nextInt(lifts.size)]
                var guard = 0
                while (hypot(next.bx - lift.tx, next.by - lift.ty) > 2800f && guard++ < 200) {
                    next = lifts[rnd.nextInt(lifts.size)]
                }
                val rl = max(50f, hypot(next.bx - lift.tx, next.by - lift.ty))
                val nx = -(next.by - lift.ty) / rl
                val ny = (next.bx - lift.tx) / rl
                val bulge = (rnd.nextFloat() * 2f - 1f) * 250f
                val lane = (rnd.nextFloat() * 2f - 1f) * 15f
                d = 0f
                while (d < rl && n < per) {
                    val u = d / rl
                    val off = bulge * sin(Math.PI.toFloat() * u) + lane + 8f * sin(d / 14f)
                    val x = lift.tx + (next.bx - lift.tx) * u + nx * off + rnd.nextGaussian().toFloat() * 1.5f
                    val y = lift.ty + (next.by - lift.ty) * u + ny * off + rnd.nextGaussian().toFloat() * 1.5f
                    hf.addFix(s, x, y, z(x, y) + rnd.nextGaussian().toFloat(), t, 4f)
                    t += 1000L
                    n++
                    d += 9f + rnd.nextFloat() * 6f
                }
                // a short wait in the queue
                for (q in 0 until 20) {
                    if (n >= per) break
                    hf.addFix(s, next.bx + rnd.nextGaussian().toFloat() * 3f, next.by + rnd.nextGaussian().toFloat() * 3f, z(next.bx, next.by), t, 4f)
                    t += 1000L
                    n++
                }
                lift = next
            }
        }
        hf.flushTracks()
        return hf
    }
}
