package app.skiin.viewer

import app.skiin.data.CsvFormat
import app.skiin.data.MapEditEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The description of a building, its storage in a map_edits row, its 3D model and its consensus (pure JVM). */
class BuildingSpecTest {

    private val enu = Enu(47.0, 10.3)
    private var clock = 5_000L

    private fun row(id: String, dev: String, x: Float, y: Float, spec: BuildingSpec): MapEditEntity = spec.applyTo(
        MapEditEntity(editId = id, deviceId = dev, timeMs = clock++, kind = EditKind.BUILDING, lat = enu.lat(y.toDouble()), lon = enu.lon(x.toDouble())),
    )

    // ------------------------------------------------------------------ JSON

    @Test
    fun jsonRoundTripKeepsEveryValue() {
        val s = BuildingSpec(BuildingType.HOTEL, 31.5f, 14f, 5, RoofType.HIP, 0xEFE6D2, 0x6A3B2E, 135f, "Hotel \"Post\" \\ Ischgl, מלון")
        val json = s.toJson()
        assertEquals(s, BuildingSpec.fromJson(json))
        assertTrue(json.startsWith("{\"v\":1,"))
        // every preset survives the trip too
        for (t in BuildingType.ALL) assertEquals(BuildingSpec.preset(t), BuildingSpec.fromJson(BuildingSpec.preset(t).toJson()))
    }

    @Test
    fun jsonOfSomebodyElseIsReadLeniently() {
        // what a photo-to-building helper might answer: other order, spaces, quoted numbers, a colour
        // without '#', lower case, an unknown key, a nested value
        val s = BuildingSpec.fromJson(
            """ { "name" : "Chalet Anna", "roof":"HIP", "floors": "3", "width": 12.26, "extra": {"a":[1,2,{"b":"}"}]},
                  "type":"House", "wallColor":"8a5a3c", "rotation": -90, "confidence": 0.8, "length": 9 } """,
        )
        assertNotNull(s)
        s!!
        assertEquals(BuildingType.HOUSE, s.type)
        assertEquals(RoofType.HIP, s.roof)
        assertEquals(3, s.floors)
        assertEquals(12.26f, s.widthM, 0.001f)
        assertEquals(9f, s.lengthM, 0.001f)
        assertEquals(0x8A5A3C, s.wallColor)
        assertEquals(BuildingSpec.preset(BuildingType.HOUSE).roofColor, s.roofColor)
        assertEquals(270f, s.rotationDeg, 0.001f)
        assertEquals("Chalet Anna", s.name)
    }

    @Test
    fun missingKeysTakeThePresetOfTheType() {
        val s = BuildingSpec.fromJson("""{"type":"hut"}""")
        assertEquals(BuildingSpec.preset(BuildingType.HUT), s)
        assertEquals(BuildingSpec.preset(BuildingType.HOUSE), BuildingSpec.fromJson("{}"))
    }

    @Test
    fun notJsonIsNull() {
        assertNull(BuildingSpec.fromJson(null))
        assertNull(BuildingSpec.fromJson(""))
        assertNull(BuildingSpec.fromJson("47.012345,10.298765;47.012999,10.299111"))
        assertNull(BuildingSpec.fromJson("[1,2,3]"))
        assertNull(BuildingSpec.fromJson("{\"type\":\"house\""))
        assertNull(BuildingSpec.fromJson("{\"name\":\"open"))
    }

    @Test
    fun anyValueIsClampedIntoItsRange() {
        val wild = BuildingSpec("castle", Float.NaN, 5000f, 99, "dome", -1, 0x1FFFFFF, -725f, "x".repeat(300) + "\n").sanitized()
        assertEquals(BuildingType.HOUSE, wild.type)
        assertTrue(wild.widthM in BuildingSpec.MIN_SIDE_M..BuildingSpec.MAX_SIDE_M)
        assertEquals(BuildingSpec.MAX_SIDE_M, wild.lengthM, 0f)
        assertEquals(BuildingSpec.MAX_FLOORS, wild.floors)
        assertTrue(wild.roof in RoofType.ALL)
        assertEquals(0xFFFFFF, wild.wallColor)
        assertEquals(0xFFFFFF, wild.roofColor)
        assertEquals(355f, wild.rotationDeg, 0.001f)
        assertEquals(BuildingSpec.MAX_NAME, wild.name.length)
        val tiny = BuildingSpec(widthM = 0.2f, lengthM = -4f, floors = 0, rotationDeg = Float.POSITIVE_INFINITY).sanitized()
        assertEquals(BuildingSpec.MIN_SIDE_M, tiny.widthM, 0f)
        assertEquals(BuildingSpec.MIN_SIDE_M, tiny.lengthM, 0f)
        assertEquals(1, tiny.floors)
        assertEquals(0f, tiny.rotationDeg, 0f)
        // sanitising twice changes nothing
        assertEquals(wild, wild.sanitized())
        // the JSON of a wild spec is the JSON of the sane one
        val back = BuildingSpec.fromJson("""{"type":"hotel","width":1e9,"floors":-3,"roof":7,"wallColor":"#GGGGGG","rotation":"north"}""")!!
        assertEquals(BuildingSpec.MAX_SIDE_M, back.widthM, 0f)
        assertEquals(1, back.floors)
        assertEquals(BuildingSpec.preset(BuildingType.HOTEL).roof, back.roof)
        assertEquals(BuildingSpec.preset(BuildingType.HOTEL).wallColor, back.wallColor)
        assertEquals(BuildingSpec.preset(BuildingType.HOTEL).rotationDeg, back.rotationDeg, 0f)
    }

    // ------------------------------------------------------------------ storage

    @Test
    fun rowSurvivesTheCsvLineUnchanged() {
        val spec = BuildingSpec.preset(BuildingType.HUT).copy(name = "Gipfelhütte, \"oben\"", rotationDeg = 215f)
        val e = row("b1", "dev-a", 120f, -40f, spec).let { it.copy(note = EditMeta.parse(it.note).copy(text = "soup, closed on Monday").encode()) }
        assertEquals(EditKind.BUILDING, e.kind)
        val rec = CsvFormat.decode(CsvFormat.mapEditLine(e))
        assertTrue(rec is CsvFormat.Record.MapEdit)
        val back = (rec as CsvFormat.Record.MapEdit).edit
        assertEquals(e.geometry, back.geometry)
        assertEquals(e.note, back.note)
        assertEquals(spec, BuildingSpec.fromRow(back))
        // the type and the name are also where every other object keeps them
        val meta = EditMeta.parse(back.note)
        assertEquals(BuildingType.HUT, meta.sub)
        assertEquals(spec.name, meta.name)
        assertEquals("soup, closed on Monday", meta.text)
    }

    @Test
    fun aRowWithoutJsonIsThePresetOfItsType() {
        val e = MapEditEntity(
            editId = "b2", deviceId = "dev-a", timeMs = 1, kind = EditKind.BUILDING, lat = 47.0, lon = 10.3,
            note = EditMeta(sub = BuildingType.HOTEL, name = "Post").encode(),
        )
        assertEquals(BuildingSpec.preset(BuildingType.HOTEL).copy(name = "Post"), BuildingSpec.fromRow(e))
        // and garbage in the geometry column cannot break it
        assertEquals(BuildingSpec.preset(BuildingType.HOUSE), BuildingSpec.fromRow(e.copy(geometry = "{{{", note = "")))
    }

    @Test
    fun theNameDialogWins() {
        // the name is edited through the meta text (like every other object): it beats the one inside the JSON
        val e = row("b3", "dev-a", 0f, 0f, BuildingSpec.preset(BuildingType.HOUSE).copy(name = "old"))
        val renamed = e.copy(note = EditMeta.parse(e.note).copy(name = "new").encode())
        assertEquals("new", BuildingSpec.fromRow(renamed).name)
    }

    // ------------------------------------------------------------------ shape

    @Test
    fun footprintTurnsWithTheBuilding() {
        val s = BuildingSpec(widthM = 10f, lengthM = 6f, rotationDeg = 0f)
        // facing north: the front is the northern side, the right side the eastern one
        assertEquals(0f, s.frontX(), 1e-5f)
        assertEquals(1f, s.frontY(), 1e-5f)
        assertEquals(1f, s.rightX(), 1e-5f)
        val c = s.footprint(100f, 200f)
        assertEquals(105f, c[0], 1e-3f)
        assertEquals(203f, c[1], 1e-3f)
        assertTrue(s.covers(100f, 200f, 104.5f, 202.5f, 0f))
        assertFalse(s.covers(100f, 200f, 103f, 204f, 0f))
        // facing east: the long side now runs north - south
        val e = s.copy(rotationDeg = 90f)
        assertTrue(e.covers(100f, 200f, 102.5f, 204.5f, 0f))
        assertFalse(e.covers(100f, 200f, 104.5f, 202.5f, 0f))
        assertTrue(e.covers(100f, 200f, 104.5f, 202.5f, 3f))
    }

    @Test
    fun everyBuildingBakesIntoACleanMesh() {
        val slope = { x: Float, y: Float -> 1500f + 0.2f * x - 0.1f * y }
        for (t in BuildingType.ALL) for (roof in RoofType.ALL) for (rot in floatArrayOf(0f, 35f, 180f, 290f)) {
            val s = BuildingSpec.preset(t).copy(roof = roof, rotationDeg = rot)
            val b = MeshBuilder(1024)
            BuildingMesh.bake(b, s, 40f, -20f, slope, 1.5f)
            assertTrue("$t / $roof: no triangles", b.size >= 7 * 3 * 20)
            assertEquals(0, b.size % 21)
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            var i = 0
            while (i < b.size) {
                val x = b.data[i]; val y = b.data[i + 1]; val z = b.data[i + 2]
                assertFalse("$t / $roof: NaN", x.isNaN() || y.isNaN() || z.isNaN())
                // nothing strays far from the footprint (the terrace of a hut, the eaves)
                assertTrue("$t / $roof: vertex ${abs(x - 40f)}, ${abs(y + 20f)} m from the middle", abs(x - 40f) < s.reachM + 6f && abs(y + 20f) < s.reachM + 6f)
                for (k in 3..6) assertTrue(b.data[i + k] in 0f..1f)
                if (z < lo) lo = z
                if (z > hi) hi = z
                i += 7
            }
            // it stands ON the slope: the foundation reaches the lowest corner, the roof is above the walls
            // (heights are baked divided by the exaggeration of the view: 1.5 here)
            val floor = 1500f + 0.2f * 40f + 0.1f * 20f
            assertTrue("$t / $roof: floats above the ground", lo < floor - 1f)
            assertTrue("$t / $roof: lower than its walls", hi > floor + s.wallM / 1.5f)
            assertTrue("$t / $roof: ${hi - floor} m high", hi < floor + (s.wallM + s.reachM + 8f) / 1.5f + 8f)
        }
    }

    // ------------------------------------------------------------------ consensus

    @Test
    fun oneAuthorsBuildingsStayApartAndAreDrawnAsGiven() {
        val a = BuildingSpec.preset(BuildingType.HOUSE).copy(rotationDeg = 40f)
        val b = BuildingSpec.preset(BuildingType.SHED)
        val m = EditConsensus.merge(listOf(row("h", "me", 0f, 0f, a), row("s", "me", 14f, 0f, b)), enu, "me")
        val pts = m.points.filter { it.kind == EditKind.BUILDING }
        assertEquals(2, pts.size)
        assertEquals(a, BuildingSpec.of(pts.first { it.sub == BuildingType.HOUSE }.spec, EditMeta.EMPTY))
        assertEquals(b, BuildingSpec.of(pts.first { it.sub == BuildingType.SHED }.spec, EditMeta.EMPTY))
        // the snow is asked to exist under them
        assertTrue(m.heights.seeds.isNotEmpty())
    }

    @Test
    fun twoAuthorsOnTheSameSpotAreOneBuildingOfTheNewerShape() {
        val first = row("a", "anna", 0f, 0f, BuildingSpec.preset(BuildingType.HOUSE).copy(name = "Chalet"))
        val second = row("b", "ben", 8f, 6f, BuildingSpec.preset(BuildingType.HOTEL).copy(floors = 3, name = "Chalet"))
        val m = EditConsensus.merge(listOf(first, second), enu, "anna")
        val pts = m.points.filter { it.kind == EditKind.BUILDING }
        assertEquals(1, pts.size)
        val p = pts[0]
        assertEquals(2, p.authors)
        // in the middle between the two
        assertEquals(4f, p.x, 0.3f)
        assertEquals(3f, p.y, 0.3f)
        // not a blend of a chalet and a hotel: the whole shape of the newer suggestion
        val spec = BuildingSpec.of(p.spec, EditMeta(sub = p.sub, name = p.name))
        assertEquals(BuildingType.HOTEL, spec.type)
        assertEquals(3, spec.floors)
        assertEquals("Chalet", spec.name)
    }

    @Test
    fun aVoteDecidesWhoseShapeIsShown() {
        val first = row("a", "anna", 0f, 0f, BuildingSpec.preset(BuildingType.HOUSE))
        val second = row("b", "ben", 5f, 0f, BuildingSpec.preset(BuildingType.HOTEL))
        val vote = MapEditEntity(
            editId = EditConsensus.voteId("carl", "a"), deviceId = "carl", timeMs = clock++, kind = EditKind.VOTE,
            lat = first.lat, lon = first.lon, heightDeltaM = 1.0, note = EditMeta(target = "a").encode(),
        )
        val m = EditConsensus.merge(listOf(first, second, vote), enu, "me")
        val p = m.points.single { it.kind == EditKind.BUILDING }
        assertEquals(BuildingType.HOUSE, BuildingSpec.of(p.spec, EditMeta.EMPTY).type)
        // nearer to the suggestion with two voices
        assertTrue(p.x < 2.5f)
    }

    @Test
    fun farApartBuildingsOfTwoAuthorsStayTwo() {
        val m = EditConsensus.merge(
            listOf(
                row("a", "anna", 0f, 0f, BuildingSpec.preset(BuildingType.HOUSE)),
                row("b", "ben", 60f, 0f, BuildingSpec.preset(BuildingType.HOUSE)),
            ),
            enu, "anna",
        )
        assertEquals(2, m.points.count { it.kind == EditKind.BUILDING })
    }

    @Test
    fun aTapOnTheFootprintFindsTheBuilding() {
        val e = row("h", "me", 100f, 100f, BuildingSpec.preset(BuildingType.HOTEL).copy(rotationDeg = 0f))
        val tree = MapEditEntity(editId = "t", deviceId = "me", timeMs = clock++, kind = EditKind.TREE, lat = enu.lat(100.0), lon = enu.lon(130.0))
        val rows = listOf(e, tree)
        // far from the middle of the hotel, but on its floor
        assertEquals("h", EditConsensus.findNear(rows, enu, 112f, 104f, 4f)?.editId)
        // beside it
        assertNull(EditConsensus.findNear(rows, enu, 100f, 115f, 4f))
        // the tree next to it is still its own target
        assertEquals("t", EditConsensus.findNear(rows, enu, 129f, 100f, 4f)?.editId)
    }

    @Test
    fun onASteepSlopeTheBuildingIsDugIn() {
        // 45 % of slope across a hut of 14 x 10 m: the corners differ by several metres
        val slope = { x: Float, _: Float -> 2000f + 0.45f * x }
        val s = BuildingSpec.preset(BuildingType.HUT).copy(rotationDeg = 0f)
        val c = s.footprint(0f, 0f, 0.3f)
        var zLo = Float.MAX_VALUE
        var zHi = -Float.MAX_VALUE
        for (k in 0 until 4) {
            val g = slope(c[k * 2], c[k * 2 + 1])
            if (g < zLo) zLo = g
            if (g > zHi) zHi = g
        }
        assertTrue(zHi - zLo > 5f)
        val b = MeshBuilder(1024)
        BuildingMesh.bake(b, s, 0f, 0f, slope, 1f)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var i = 0
        while (i < b.size) {
            val z = b.data[i + 2]
            if (z < lo) lo = z
            if (z > hi) hi = z
            i += 7
        }
        // the floor lies between the corners (not on the highest one: that made a plinth as tall as the
        // hut), at most one floor under the snow on the uphill side
        val floor = maxOf(zLo + (zHi - zLo) * BuildingMesh.SEAT, zHi - BuildingMesh.MAX_DIG_M)
        assertTrue(floor < zHi - 1f)
        assertTrue("the foundation ends ${lo - zLo} m above the lowest corner", lo <= zLo)
        assertTrue("top ${hi - floor} m above the floor", hi > floor + s.wallM && hi < floor + s.wallM + s.reachM + 3f)
    }

    @Test
    fun upCloseATouchOnTheBodyOfATreeFindsIt() {
        val rows = listOf(
            MapEditEntity(editId = "tree", deviceId = "me", timeMs = 1, kind = EditKind.TREE, lat = enu.lat(100.0), lon = enu.lon(100.0)),
            MapEditEntity(editId = "big", deviceId = "me", timeMs = 2, kind = EditKind.TREE, lat = enu.lat(100.0), lon = enu.lon(200.0), radiusM = 30.0),
            MapEditEntity(editId = "rock", deviceId = "me", timeMs = 3, kind = EditKind.ROCK, lat = enu.lat(300.0), lon = enu.lon(100.0)),
        )
        // a fingertip of one metre (the camera stands between the trees): the crown still counts ...
        assertEquals("tree", EditConsensus.findNear(rows, enu, 103f, 100f, 1f)?.editId)
        // ... but the snow beside the tree is free for the next one
        assertNull(EditConsensus.findNear(rows, enu, 105f, 100f, 1f))
        // a tree made bigger has a bigger body
        assertEquals("big", EditConsensus.findNear(rows, enu, 207f, 100f, 1f)?.editId)
        assertEquals("rock", EditConsensus.findNear(rows, enu, 102f, 300f, 1f)?.editId)
        assertNull(EditConsensus.findNear(rows, enu, 104f, 300f, 1f))
        // from far away the fingertip is what counts, as before
        assertEquals("tree", EditConsensus.findNear(rows, enu, 118f, 100f, 20f)?.editId)
    }
}
