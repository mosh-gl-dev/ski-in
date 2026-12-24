package app.skiin.nav

import app.skiin.planet.Planet
import app.skiin.planet.PlanetCamera
import app.skiin.planet.PlanetSite
import app.skiin.planet.PlanetView
import app.skiin.resorts.ResortDetail
import app.skiin.resorts.ResortPack
import app.skiin.resorts.SiteCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.Random

/** Navigation over the shipped planets: the real runs and lifts, not made-up ones. */
class NavTest {

    companion object {
        private fun asset(name: String): File? = listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name")).firstOrNull { it.isFile }

        private val austria: Planet? by lazy { asset("planets/at_20k.planet")?.let { Planet.parse("at_20k", it.readBytes()) } }
        private val caucasus: Planet? by lazy { asset("planets/caucasus_5k.planet")?.let { Planet.parse("caucasus_5k", it.readBytes()) } }
        private val france: Planet? by lazy { asset("planets/fr_22k.planet")?.let { Planet.parse("fr_22k", it.readBytes()) } }
        private val italy: Planet? by lazy { asset("planets/it_22k.planet")?.let { Planet.parse("it_22k", it.readBytes()) } }
        private val pack: ResortPack? by lazy {
            asset("resorts_europe.skibin")?.let { f ->
                ResortPack { offset, length ->
                    RandomAccessFile(f, "r").use { raf ->
                        val b = ByteArray(minOf(length.toLong(), raf.length() - offset).toInt())
                        raf.seek(offset); raf.readFully(b); b
                    }
                }
            }
        }
        private val catalog: SiteCatalog? by lazy { asset("resort_sites.json.gz")?.inputStream()?.use { SiteCatalog.read(it) } }

        private fun details(s: PlanetSite): List<ResortDetail> =
            (catalog?.sites?.firstOrNull { it.id == s.id }?.areas ?: listOf(s.area)).mapNotNull { pack?.load(it) }

        private val nets = HashMap<String, SiteNet>()
        private fun net(p: Planet, id: String): SiteNet = nets.getOrPut(id) { p.sites.first { it.id == id }.let { SiteNet.build(p, it, details(it)) } }

        private const val ISCHGL = "3e67d6a45d39"
        private const val GUDAURI = "fd890b34b239"

        private fun tell(r: SkiRoute): String = r.legs.joinToString("\n") {
            "  %-8s %-26s g%d %5.2f km %5.1f min %s %s".format(it.kind, ((it.line?.ref ?: "") + " " + (it.line?.name ?: "")).trim(), it.grade, it.km, it.seconds / 60, it.turn, if (it.down) "down" else "")
        } + "\n  = %.2f km, %.0f min, %d lifts, too hard %.2f, walk %.2f, transfer %s".format(r.km, r.seconds / 60, r.lifts, r.tooHardKm, r.walkKm, r.hasTransfer)
    }

    private fun spot(n: SiteNet, name: String, kind: SpotKind? = null): NavSpot =
        n.spots.first { (kind == null || it.kind == kind) && (it.name.startsWith(name) || it.also.startsWith(name)) }

    private fun checkRoute(r: SkiRoute) {
        assertTrue(r.legs.isNotEmpty())
        assertEquals(0, r.legs[0].first)
        assertEquals(r.cum.size - 1, r.legs.last().last)
        for (i in 1 until r.cum.size) {
            assertTrue(r.cum[i] >= r.cum[i - 1])
            assertTrue("hole of ${r.cum[i] - r.cum[i - 1]} km", r.cum[i] - r.cum[i - 1] < 0.2f)
        }
        for (i in 1 until r.legs.size) assertEquals(r.legs[i - 1].last, r.legs[i].first)
        for (l in r.legs) assertTrue(l.seconds >= 0f && l.km >= 0f)
    }

    @Test
    fun ischglRoutes() {
        assumeTrue(austria != null)
        val n = net(austria!!, ISCHGL)
        println("spots ${n.spots.size}: " + n.spots.joinToString { it.name }.take(1500))
        for ((a, b) in listOf("Silvrettabahn A1" to "Samnaun", "Idalp" to "Palinkopf 2864", "Paznauner Taja" to "Pardorama", "Samnaun" to "Silvrettabahn A1", "Alp Trida" to "Kuhstall", "Palinkopf 2864" to "Alp Trida"))
            for (t in Taste.values()) {
                val t0 = System.nanoTime()
                val r = n.router.route(spot(n, a).dir, spot(n, b).dir, t)
                println("$a -> $b $t (${(System.nanoTime() - t0) / 1000000} ms)\n" + tell(r!!))
                checkRoute(r)
            }
    }

    @Test
    fun gudauriRoutes() {
        assumeTrue(caucasus != null)
        val n = net(caucasus!!, GUDAURI)
        println("spots ${n.spots.size}: " + n.spots.joinToString { it.name }.take(800))
        for ((a, b) in listOf("New Gudauri" to "Kobi", "Kobi" to "New Gudauri", "Khada Hut 2750" to "Snow Park"))
            for (t in Taste.values()) {
                val r = n.router.route(spot(n, a).dir, spot(n, b).dir, t)
                println("$a -> $b $t\n" + tell(r!!))
                checkRoute(r)
            }
    }

    @Test
    fun everySiteHasAWayBetweenAnyTwoOfItsPlaces() {
        val rnd = Random(5)
        for (p in listOfNotNull(austria, caucasus, france, italy)) {
            var bad = 0; var all = 0; var walkers = 0; var transfers = 0
            for (s in p.sites) {
                val t0 = System.nanoTime()
                val n = SiteNet.build(p, s, emptyList())
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (n.net.size == 0) continue
                for (k in 0 until 12) {
                    val i = rnd.nextInt(n.net.size); val j = rnd.nextInt(n.net.size)
                    val r = n.router.route(node(n, i), node(n, j), Taste.ALL)
                    all++
                    if (r == null) {
                        bad++
                        println("no way in ${s.name}")
                        continue
                    }
                    checkRoute(r)
                    if (r.hasTransfer) transfers++
                    if (r.walkKm > 0.6f) walkers++
                }
                if (s.km > 150 || ms > 400) println("${s.name}: ${n.net.size} nodes, ${n.net.eTo.size} edges, $ms ms")
            }
            println("${p.name}: $all routes, $bad without a way, $transfers with a transfer, $walkers with a long walk")
            assertEquals(0, bad)
        }
    }

    private fun node(n: SiteNet, i: Int) = floatArrayOf(n.net.nx[i] / n.net.radiusKm, n.net.ny[i] / n.net.radiusKm, n.net.nz[i] / n.net.radiusKm)

    @Test
    fun namesComeFromThePublicMap() {
        assumeTrue(austria != null && pack != null && catalog != null)
        for (s in austria!!.sites.sortedByDescending { it.km }.take(8)) {
            val n = net(austria!!, s.id)
            val lifts = n.net.lines.filter { it.isLift }
            val runs = n.net.lines.filter { it.way == Way.RUN }
            println("${s.name}: ${lifts.count { it.key.isNotEmpty() }}/${lifts.size} lifts, ${runs.count { it.key.isNotEmpty() }}/${runs.size} runs named, ${lifts.count { it.rideS > 0 }} with a ride time")
            assertTrue(lifts.count { it.key.isNotEmpty() } > lifts.size * 0.6)
        }
    }

    @Test
    fun followsTheWholeRouteAndNoticesLeavingIt() {
        assumeTrue(austria != null)
        val n = net(austria!!, ISCHGL)
        val r = n.router.route(spot(n, "Silvrettabahn A1").dir, spot(n, "Samnaun").dir, Taste.MEDIUM)!!
        val t = RouteTracker(r, n.net.radiusKm)
        val rnd = Random(1)
        var last = 0f
        var leg = 0
        var s = 0f
        val d = FloatArray(3)
        while (s < r.km) {
            at(r, s, d)
            // a fix is a dozen metres off
            val k = 0.012f / n.net.radiusKm
            for (a in 0..2) d[a] += (rnd.nextFloat() - 0.5f) * 2f * k
            t.move(d)
            assertFalse("strayed at $s", t.strayed)
            assertEquals("at $s of ${r.km}", s, t.along, 0.08f)
            assertTrue(t.leg >= leg)
            leg = t.leg
            last = t.secondsLeft
            s += 0.02f
        }
        assertTrue(t.arrived)
        assertTrue(last < 60f)
        // and somewhere else altogether
        val u = RouteTracker(r, n.net.radiusKm)
        repeat(3) { u.move(spot(n, "Palinkopf 2864").dir) }
        assertTrue(u.strayed)
    }

    @Test
    fun aClosedLiftIsNotUsed() {
        assumeTrue(austria != null)
        val n = net(austria!!, ISCHGL)
        val a = spot(n, "Idalp").dir; val b = spot(n, "Palinkopf 2864").dir
        val r = n.router.route(a, b, Taste.MEDIUM)!!
        val shut = r.legs.first { it.kind == LegKind.LIFT }.lines
        val q = n.router.route(a, b, Taste.MEDIUM, shut)
        assertNotNull(q)
        assertTrue(q!!.legs.none { l -> l.lines.any { it in shut } })
        println("closed $shut\n" + tell(q))
    }

    @Test
    fun fromTheMiddleOfALift() {
        assumeTrue(austria != null)
        val n = net(austria!!, ISCHGL)
        val l = n.net.lines.indexOfFirst { it.ref == "L2" }
        val d = FloatArray(3)
        LineWalk(n.net.lines[l].pts, n.net.radiusKm).at(n.net.lengthKm[l] * 0.5f, d)
        for (a in 0..2) d[a] /= n.net.radiusKm
        val ride = n.ridingAt(d)
        assertNotNull(ride)
        assertEquals(l, ride!!.line)
        val r = n.router.route(d, spot(n, "Idalp").dir, Taste.MEDIUM, emptySet(), ride)!!
        println(tell(r))
        assertEquals(LegKind.LIFT, r.legs[0].kind)
        assertEquals("L2", r.legs[0].line!!.ref)
    }

    @Test
    fun aRecognizedRideIsLeftAtTheStationItGoesTo() {
        assumeTrue(austria != null)
        val n = net(austria!!, ISCHGL)
        val l = n.net.lines.indexOfFirst { it.ref == "A1" }
        val len = n.net.lengthKm[l]
        val goal = spot(n, "Idalp").dir
        for (way in intArrayOf(1, -1)) {
            val ride = n.riding(n.net.lines[l].id, 0.4f, way)!!
            assertEquals(l, ride.line)
            val d = FloatArray(3)
            LineWalk(n.net.lines[l].pts, n.net.radiusKm).at(len * 0.4f, d)
            for (a in 0..2) d[a] /= n.net.radiusKm
            val r = n.router.route(d, goal, Taste.MEDIUM, emptySet(), ride)!!
            println("way $way\n" + tell(r))
            checkRoute(r)
            val first = r.legs[0]
            assertEquals(LegKind.LIFT, first.kind)
            assertTrue(l in first.lines)
            // going down it has to come up again, going up it does not
            val up = (way > 0) != n.net.reversed[l]
            assertEquals(!up, first.down)
            if (up) assertTrue(r.legs.drop(1).none { l in it.lines })
        }
        assertEquals(null, n.riding(-5, 0.4f, 1))
    }

    @Test
    fun theWholeWayIsSeenAboveTheSheet() {
        assumeTrue(austria != null)
        val p = austria!!
        val rnd = Random(9)
        // a Galaxy A16: under the buttons, above the sheet
        val l = 80f; val t = 400f; val r = 1000f; val b = 1080f
        var loose = 0; var all = 0; var out = 0
        for (s in p.sites.sortedByDescending { it.km }.take(12)) {
            val n = net(p, s.id)
            for (k in 0 until 8) {
                val way = n.router.route(node(n, rnd.nextInt(n.net.size)), node(n, rnd.nextInt(n.net.size)), Taste.ALL) ?: continue
                if (way.km < 2f) continue
                val cam = PlanetCamera(p)
                cam.setViewport(1080, 2340)
                // from the site, turned anyhow, or from all the way out
                if (k % 2 == 0) cam.flyTo(s.centre[0], s.centre[1], s.centre[2], 12.0, 0.1)
                val v = PlanetView()
                repeat(60) { cam.frame(0.05f, v) }
                cam.twist(rnd.nextFloat() * 6f)
                cam.flyToSee(way.pts, l, t, r, b, 3.2, 1.0)
                repeat(200) { cam.frame(0.05f, v) }
                val q = FloatArray(2)
                var x0 = 1e9f; var x1 = -1e9f; var y0 = 1e9f; var y1 = -1e9f
                for (i in 0 until way.pts.size / 3) {
                    assertTrue(v.project(way.pts[i * 3], way.pts[i * 3 + 1], way.pts[i * 3 + 2], q))
                    x0 = minOf(x0, q[0]); x1 = maxOf(x1, q[0]); y0 = minOf(y0, q[1]); y1 = maxOf(y1, q[1])
                }
                all++
                val what = "${s.name} $k: ${way.km} km, dist ${v.dist}: $x0..$x1, $y0..$y1"
                if (!(x0 > l - 25 && x1 < r + 25 && y0 > t - 25 && y1 < b + 25)) { out++; println("outside: $what") }
                if (maxOf((x1 - x0) / (r - l), (y1 - y0) / (b - t)) < 0.8f && v.dist > 3.3f) {
                    loose++
                    println("loose: $what")
                }
            }
        }
        println("framed $all ways, $loose of them smaller than they could be")
        assertTrue(all > 40)
        assertEquals(0, out)
        assertTrue(loose < all / 10)
    }

    private fun at(r: SkiRoute, s: Float, out: FloatArray) {
        var i = 0
        while (i < r.cum.size - 2 && r.cum[i + 1] < s) i++
        val t = if (r.cum[i + 1] > r.cum[i]) (s - r.cum[i]) / (r.cum[i + 1] - r.cum[i]) else 0f
        for (a in 0..2) out[a] = r.pts[i * 3 + a] + (r.pts[i * 3 + 3 + a] - r.pts[i * 3 + a]) * t
        val l = kotlin.math.sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        for (a in 0..2) out[a] /= l
    }
}
