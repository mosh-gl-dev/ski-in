package app.skiin.viewer

import android.content.Context
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceEntity
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.PointEntity
import java.util.Random
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Synthetic data for desk testing, stored under fake device ids so it can be removed without
 * touching real data.
 *
 * [generate] builds a cone-shaped mountain (~950 m of vertical, gentle ridges and bumps) next to the
 * phone's last known position (or in the French Alps when the DB is empty), with three lifts and nine
 * pistes, and lets three demo skiers ride and ski it at 1 Hz for a few hours each: ~51,000 points with
 * realistic speed, bearing, accuracy, GPS noise, piste width, stops and about 1% bad fixes (so the
 * accuracy filter has something to hide).
 *
 * Both functions are BLOCKING: call them off the main thread. Neither throws.
 */
object DemoData {

    const val DEMO_DEVICE_ID = DeviceIdentity.DEMO_DEVICE_ID

    /** All fake devices; the first one is [DEMO_DEVICE_ID]. */
    private val DEMO_IDS = arrayOf(DEMO_DEVICE_ID, "demo-2", "demo-3")
    private val DEMO_NAMES = arrayOf("Demo 1", "Demo 2", "Demo 3")
    private val DEMO_AVATARS = arrayOf(
        "{\"m\":\"ski\",\"j\":\"#E53935\",\"p\":\"#263238\",\"h\":\"#FDD835\",\"g\":\"#29B6F6\",\"s\":\"#7E57C2\",\"b\":\"#37474F\"}",
        "{\"m\":\"board\",\"j\":\"#1E66F5\",\"p\":\"#F5F5F5\",\"h\":\"#EC407A\",\"g\":\"#FDD835\",\"s\":\"#FB8C00\",\"b\":\"#263238\"}",
        "{\"m\":\"ski\",\"j\":\"#7CB342\",\"p\":\"#90A4AE\",\"h\":\"#F5F5F5\",\"g\":\"#E53935\",\"s\":\"#00897B\",\"b\":\"#263238\"}",
    )
    private const val POINTS_PER_SKIER = 17_000
    private const val BATCH = 2_000

    /** Summit position relative to the anchor (metres east / north) and mountain size. */
    private const val SUMMIT_X = 700.0
    private const val SUMMIT_Y = 2300.0
    private const val MOUNTAIN_RADIUS = 2750.0
    private const val MOUNTAIN_HEIGHT = 950.0

    /**
     * Replaces any previous demo data with a fresh set.
     * @return number of points actually inserted
     */
    @JvmStatic
    fun generate(context: Context): Int {
        val app = context.applicationContext
        return try {
            doGenerate(app)
        } catch (t: Throwable) {
            try {
                EventLog.error(app, "DemoData.generate", t)
            } catch (_: Throwable) {
            }
            0
        }
    }

    /** Deletes the demo devices' points, events and device rows. @return number of deleted points */
    @JvmStatic
    fun delete(context: Context): Int {
        return try {
            deleteAll(AppDatabase.get(context.applicationContext))
        } catch (_: Throwable) {
            0
        }
    }

    private fun deleteAll(db: AppDatabase): Int {
        var n = 0
        for (id in DEMO_IDS) {
            try {
                db.devices().delete(id)
                db.events().deleteByDevice(id)
                n += db.points().deleteByDevice(id)
            } catch (_: Throwable) {
            }
        }
        return n
    }

    // ------------------------------------------------------------------ world

    /** Station in polar coordinates around the summit: radius (m) and compass angle (rad). */
    private class Station(val r: Double, val a: Double) {
        val x: Double get() = SUMMIT_X + r * sin(a)
        val y: Double get() = SUMMIT_Y + r * cos(a)
    }

    private class Lift(val base: Station, val top: Station)

    /** A piste from the top of lift [from] to the base of lift [to]; [bulge] bends its route sideways. */
    private class Run(val from: Int, val to: Int, val bulge: Double) {
        lateinit var px: DoubleArray
        lateinit var py: DoubleArray
        lateinit var cum: DoubleArray
        val length: Double get() = cum[cum.size - 1]
    }

    private class Terrain(private val baseAlt: Double) {
        private val offset: Double = baseAlt - raw(0.0, 0.0)

        fun z(x: Double, y: Double): Double = raw(x, y) + offset

        private fun raw(x: Double, y: Double): Double {
            val dx = x - SUMMIT_X
            val dy = y - SUMMIT_Y
            val r = hypot(dx, dy)
            val ang = atan2(dx, dy)
            val f = (1.0 - min(r / MOUNTAIN_RADIUS, 1.0)).pow(1.25)
            val ridges = 1.0 + 0.13 * sin(3.0 * ang + 0.7) * min(1.0, r / 500.0)
            val bumps = 26.0 * sin(x / 260.0) * cos(y / 310.0) + 9.0 * sin(x / 85.0 + 1.3) * sin(y / 110.0)
            // outside the cone: gently rolling valley floor
            return MOUNTAIN_HEIGHT * f * ridges + bumps * (0.35 + 0.65 * f)
        }
    }

    private fun doGenerate(app: Context): Int {
        val db = AppDatabase.get(app)
        val dao = db.points()
        deleteAll(db)

        val ownId = try {
            DeviceIdentity.deviceId(app)
        } catch (_: Throwable) {
            ""
        }
        val anchor = (if (ownId.isNotEmpty()) dao.lastPointForDevice(ownId) else null) ?: dao.lastPoint()
        val lat0 = anchor?.lat ?: 45.2975
        val lon0 = anchor?.lon ?: 6.5800
        var baseAlt = anchor?.mslAlt ?: anchor?.alt ?: 1800.0
        if (!(baseAlt > -400.0 && baseAlt < 6000.0)) baseAlt = 1800.0
        val enu = Enu(lat0, lon0)
        val terrain = Terrain(baseAlt)

        val lifts = arrayOf(
            Lift(Station(2350.0, rad(197.0)), Station(130.0, rad(205.0))),
            Lift(Station(2150.0, rad(132.0)), Station(380.0, rad(118.0))),
            Lift(Station(1950.0, rad(256.0)), Station(950.0, rad(264.0))),
        )
        val runs = arrayOf(
            Run(0, 0, 0.34), Run(0, 0, -0.30), Run(0, 1, 0.16), Run(0, 2, -0.12),
            Run(1, 1, 0.30), Run(1, 0, 0.10), Run(1, 1, -0.26),
            Run(2, 2, 0.22), Run(2, 0, -0.20),
        )
        for (run in runs) buildPath(run, lifts[run.from].top, lifts[run.to].base)

        val now = System.currentTimeMillis()
        val startMs = (now - (POINTS_PER_SKIER + 120) * 1000L) / 1000L * 1000L
        var inserted = 0
        for (s in DEMO_IDS.indices) {
            inserted += simulate(db, enu, terrain, lifts, runs, DEMO_IDS[s], startMs, Random(4242L + s * 977L), s)
            try {
                db.devices().upsert(DeviceEntity(DEMO_IDS[s], DEMO_NAMES[s], DEMO_AVATARS[s], now))
            } catch (_: Throwable) {
            }
        }
        return inserted
    }

    private fun buildPath(run: Run, top: Station, base: Station) {
        val n = 400
        val px = DoubleArray(n + 1)
        val py = DoubleArray(n + 1)
        val cum = DoubleArray(n + 1)
        var da = base.a - top.a
        while (da > PI) da -= 2 * PI
        while (da < -PI) da += 2 * PI
        for (i in 0..n) {
            val u = i.toDouble() / n
            val smooth = u * u * (3 - 2 * u)
            val a = top.a + da * smooth + run.bulge * sin(PI * u) + 0.05 * sin(u * 23.0 + run.bulge * 40.0)
            val r = top.r + (base.r - top.r) * u.pow(0.9)
            px[i] = SUMMIT_X + r * sin(a)
            py[i] = SUMMIT_Y + r * cos(a)
            cum[i] = if (i == 0) 0.0 else cum[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
        }
        run.px = px
        run.py = py
        run.cum = cum
    }

    // ------------------------------------------------------------------ simulation

    private class Sim(
        val db: AppDatabase,
        val enu: Enu,
        val deviceId: String,
        val rnd: Random,
        var timeMs: Long,
    ) {
        val batch = ArrayList<PointEntity>(BATCH)
        var produced = 0
        var inserted = 0
        var battery = 96.0

        fun full(): Boolean = produced >= POINTS_PER_SKIER

        /** Records one 1 Hz fix at the true position (x, y, z) moving at [speed] m/s towards [bearingDeg]. */
        fun emit(x: Double, y: Double, z: Double, speed: Double, bearingDeg: Double) {
            if (full()) return
            val bad = rnd.nextDouble() < 0.01
            val sigma = if (bad) 25.0 + rnd.nextDouble() * 30.0 else 1.3
            val hAcc = if (bad) 35.0 + rnd.nextDouble() * 50.0 else 2.5 + rnd.nextDouble() * 4.0
            val nx = x + rnd.nextGaussian() * sigma
            val ny = y + rnd.nextGaussian() * sigma
            val nz = z + rnd.nextGaussian() * (if (bad) 20.0 else 1.1)
            var b = bearingDeg + rnd.nextGaussian() * (if (speed < 1.0) 40.0 else 3.0)
            b = ((b % 360.0) + 360.0) % 360.0
            battery = max(15.0, battery - 0.0012)
            batch.add(
                PointEntity(
                    deviceId = deviceId,
                    timeMs = timeMs,
                    elapsedRealtimeNs = 0,
                    lat = enu.lat(ny),
                    lon = enu.lon(nx),
                    alt = nz + 48.0,
                    mslAlt = nz,
                    hAcc = hAcc,
                    vAcc = if (bad) 30.0 else 3.0 + rnd.nextDouble() * 3.0,
                    speed = max(0.0, speed + rnd.nextGaussian() * 0.25),
                    speedAcc = 0.5,
                    bearing = b,
                    provider = "demo",
                    pressureHpa = null,
                    battery = battery.toInt(),
                    isMock = true,
                )
            )
            timeMs += 1000L
            produced++
            if (batch.size >= BATCH) flush()
        }

        fun flush() {
            if (batch.isEmpty()) return
            try {
                val ids = db.points().insertAll(ArrayList(batch))
                for (id in ids) if (id != -1L) inserted++
            } catch (_: Throwable) {
            }
            batch.clear()
        }
    }

    private fun simulate(
        db: AppDatabase, enu: Enu, terrain: Terrain, lifts: Array<Lift>, runs: Array<Run>,
        deviceId: String, startMs: Long, rnd: Random, skier: Int,
    ): Int {
        val sim = Sim(db, enu, deviceId, rnd, startMs)
        var lift = skier % lifts.size
        val skill = 0.85 + 0.15 * skier // demo skiers differ a little in speed
        while (!sim.full()) {
            // ---- ride the lift
            val l = lifts[lift]
            val bx = l.base.x; val by = l.base.y
            val tx = l.top.x; val ty = l.top.y
            val bz = terrain.z(bx, by)
            val tz = terrain.z(tx, ty)
            val len = hypot(tx - bx, ty - by)
            val bearing = Math.toDegrees(atan2(tx - bx, ty - by))
            // queue at the bottom
            standStill(sim, terrain, bx + rnd.nextGaussian() * 4, by + rnd.nextGaussian() * 4, 12 + rnd.nextInt(30))
            var d = 0.0
            while (d < len && !sim.full()) {
                val u = d / len
                val x = bx + (tx - bx) * u
                val y = by + (ty - by) * u
                val z = max(bz + (tz - bz) * u, terrain.z(x, y)) + 7.0
                val v = 4.6 + 0.15 * sin(d / 40.0)
                sim.emit(x, y, z, v, bearing)
                d += v
            }
            standStill(sim, terrain, tx + rnd.nextGaussian() * 5, ty + rnd.nextGaussian() * 5, 6 + rnd.nextInt(20))

            // ---- pick a piste that starts here and ski it
            var run = runs[rnd.nextInt(runs.size)]
            var guard = 0
            while (run.from != lift && guard++ < 64) run = runs[rnd.nextInt(runs.size)]
            if (run.from != lift) run = runs.first { it.from == lift }
            val lane = (rnd.nextDouble() * 2 - 1) * 16.0
            val phase = rnd.nextDouble() * 6.28
            val carve = 6.0 + rnd.nextDouble() * 7.0
            val wave = 60.0 + rnd.nextDouble() * 50.0
            var v = 4.0
            var s = 0.0
            var prevX = run.px[0]
            var prevY = run.py[0]
            var seg = 0
            while (s < run.length && !sim.full()) {
                while (seg < run.cum.size - 2 && run.cum[seg + 1] < s) seg++
                val segLen = max(1e-6, run.cum[seg + 1] - run.cum[seg])
                val f = ((s - run.cum[seg]) / segLen).coerceIn(0.0, 1.0)
                val cx = run.px[seg] + (run.px[seg + 1] - run.px[seg]) * f
                val cy = run.py[seg] + (run.py[seg + 1] - run.py[seg]) * f
                val dirX = (run.px[seg + 1] - run.px[seg]) / segLen
                val dirY = (run.py[seg + 1] - run.py[seg]) / segLen
                // fade the lateral offsets in / out near the stations so everybody meets at the lift
                val edge = min(1.0, min(s, run.length - s) / 120.0)
                val lateral = (lane + carve * sin(2 * PI * s / wave + phase)) * edge
                val x = cx + dirY * lateral
                val y = cy - dirX * lateral
                val z = terrain.z(x, y)
                val heading = Math.toDegrees(atan2(x - prevX, y - prevY))
                sim.emit(x, y, z, hypot(x - prevX, y - prevY).coerceAtMost(25.0), heading)
                prevX = x; prevY = y
                // speed follows the steepness a little, plus the skier's rhythm
                val ahead = terrain.z(cx + dirX * 30.0, cy + dirY * 30.0)
                val grade = ((terrain.z(cx, cy) - ahead) / 30.0).coerceIn(0.0, 0.6)
                val target = (5.0 + 26.0 * grade + 2.5 * sin(s / 190.0 + phase)) * skill
                v += (target - v) * 0.18 + rnd.nextGaussian() * 0.35
                v = v.coerceIn(2.5, 21.0)
                s += v
                // an occasional stop on the piste
                if (rnd.nextDouble() < 0.012) {
                    standStill(sim, terrain, x, y, 5 + rnd.nextInt(35))
                    v = 3.0
                }
            }
            lift = run.to
        }
        sim.flush()
        return sim.inserted
    }

    /** Standing still for [seconds]: fixes jitter around (x, y). */
    private fun standStill(sim: Sim, terrain: Terrain, x: Double, y: Double, seconds: Int) {
        val z = terrain.z(x, y)
        var i = 0
        while (i < seconds && !sim.full()) {
            sim.emit(x, y, z, 0.1, sim.rnd.nextDouble() * 360.0)
            i++
        }
    }

    private fun rad(deg: Double): Double = Math.toRadians(deg)
}
