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

/** The consensus merge of map suggestions and the way they are stored (pure JVM, no device). */
class EditConsensusTest {

    private val enu = Enu(45.0, 6.5)
    private var clock = 1_000L

    private fun row(
        id: String, dev: String, kind: String, x: Float, y: Float,
        r: Double? = null, h: Double? = null, pts: FloatArray? = null, meta: EditMeta = EditMeta.EMPTY, deleted: Boolean = false,
    ) = MapEditEntity(
        editId = id, deviceId = dev, timeMs = clock++, kind = kind,
        lat = enu.lat(y.toDouble()), lon = enu.lon(x.toDouble()), radiusM = r, heightDeltaM = h,
        geometry = if (pts == null) "" else GeoCodec.fromLocal(enu, pts), note = meta.encode(), deleted = deleted,
    )

    private fun vote(voter: String, target: MapEditEntity, sign: Int) = MapEditEntity(
        editId = EditConsensus.voteId(voter, target.editId), deviceId = voter, timeMs = clock++, kind = EditKind.VOTE,
        lat = target.lat, lon = target.lon, heightDeltaM = sign.toDouble(), note = EditMeta(target = target.editId).encode(),
    )

    private fun square(x0: Float, y0: Float, x1: Float, y1: Float) = floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)

    private fun near(expected: Float, actual: Float, tol: Float = 0.2f) =
        assertTrue("expected $expected but was $actual", abs(expected - actual) <= tol)

    // ------------------------------------------------------------------ storage

    @Test
    fun metaRoundTripKeepsEverything() {
        val m = EditMeta(sub = "gondola", name = "כחול ~ 100% \"Express\", A=B", text = "line one\nline two", target = "abc-123")
        val enc = m.encode()
        assertFalse(enc.contains('\n'))
        assertFalse(enc.contains('"'))
        assertFalse(enc.contains(','))
        assertEquals(m, EditMeta.parse(enc))
    }

    @Test
    fun plainOldNoteIsText() {
        assertEquals(EditMeta(text = "big rock, careful"), EditMeta.parse("big rock, careful"))
        assertEquals("just text", EditMeta(text = "just text").encode())
        assertEquals(EditMeta.EMPTY, EditMeta.parse(""))
        assertEquals("", EditMeta.EMPTY.encode())
        // text that would look like meta is escaped instead of being misread
        assertEquals(EditMeta(text = "~t=x"), EditMeta.parse(EditMeta(text = "~t=x").encode()))
    }

    @Test
    fun geometryRoundTrip() {
        val pts = floatArrayOf(0f, 0f, 120.5f, -40.25f, -300f, 77f)
        val back = GeoCodec.toLocal(enu, GeoCodec.fromLocal(enu, pts))
        assertEquals(pts.size, back.size)
        for (i in pts.indices) near(pts[i], back[i], 0.15f)
        assertEquals(0, GeoCodec.decode("").size)
        assertEquals(2, GeoCodec.decode("45.1,6.2;garbage;;91,0").size)
    }

    @Test
    fun csvRoundTripOfEveryKind() {
        val all = listOf(
            row("a1", "dev-A", EditKind.AREA, 10f, 20f, pts = square(0f, 0f, 50f, 60f), meta = EditMeta(sub = AreaSub.FOREST)),
            row("a2", "dev-A", EditKind.AREA, 10f, 20f, r = 12.5, h = -14.0, pts = floatArrayOf(0f, 0f, 30f, 30f), meta = EditMeta(sub = AreaSub.VALLEY)),
            row("l1", "dev-A", EditKind.LIFT, 0f, 0f, pts = floatArrayOf(0f, 0f, 100f, 300f, 200f, 700f), meta = EditMeta(sub = "chair", name = "רכבל \"הפסגה\", 6")),
            row("p1", "dev-A", EditKind.POI, 5f, 5f, meta = EditMeta(sub = "restaurant", name = "Chez Moshe", text = "soup\nand, more")),
            row("s1", "dev-A", EditKind.STATION, 5f, 5f, meta = EditMeta(sub = "top")),
            row("y1", "dev-A", EditKind.PYLON, 5f, 5f),
            row("k1", "dev-A", EditKind.PISTE, 0f, 0f, r = 12.0, pts = floatArrayOf(0f, 0f, 10f, -200f), meta = EditMeta(sub = "black", name = "Wall")),
            row("h1", "dev-A", EditKind.HILL, 1f, 2f, r = 80.0, h = 35.0),
            row("t1", "dev-A", EditKind.TREE, 1f, 2f, deleted = true),
            vote("dev-B", row("zz", "dev-A", EditKind.TREE, 0f, 0f), -1),
        )
        for (e in all) {
            val line = CsvFormat.mapEditLine(e)
            assertFalse("one record = one line", line.contains('\n'))
            val rec = CsvFormat.decode(line)
            assertTrue(line, rec is CsvFormat.Record.MapEdit)
            val back = (rec as CsvFormat.Record.MapEdit).edit
            assertEquals(e.editId, back.editId)
            assertEquals(e.deviceId, back.deviceId)
            assertEquals(e.timeMs, back.timeMs)
            assertEquals(e.kind, back.kind)
            assertEquals(e.radiusM, back.radiusM)
            assertEquals(e.heightDeltaM, back.heightDeltaM)
            assertEquals(e.geometry, back.geometry)
            assertEquals(e.note, back.note)
            assertEquals(e.deleted, back.deleted)
            assertEquals(e.lat, back.lat, 1e-6)
            assertEquals(e.lon, back.lon, 1e-6)
            assertEquals(EditMeta.parse(e.note), EditMeta.parse(back.note))
        }
    }

    @Test
    fun recordsOfTheFirstVersionStillRead() {
        // exactly what the first edit mode wrote: no geometry, no note
        val tree = (CsvFormat.decode("M,old-1,dev-A,1700000000000,TREE,45.0010000,6.5010000,,,,,0") as CsvFormat.Record.MapEdit).edit
        val hill = (CsvFormat.decode("M,old-2,dev-A,1700000000001,HILL,45.0020000,6.5020000,60,20,,,0") as CsvFormat.Record.MapEdit).edit
        val odd = (CsvFormat.decode("M,old-3,dev-A,1700000000002,SOMETHING_NEW,45.0020000,6.5020000,,,,,0") as CsvFormat.Record.MapEdit).edit
        val m = EditConsensus.merge(listOf(tree, hill, odd), enu, "me")
        assertEquals(1, m.points.size)
        assertEquals(EditKind.TREE, m.points[0].kind)
        assertEquals(1, m.heights.sources.size)
        val hx = enu.east(hill.lon).toFloat()
        val hy = enu.north(hill.lat).toFloat()
        near(20f, m.heights.delta(hx, hy), 0.01f)
    }

    // ------------------------------------------------------------------ one author = as is

    @Test
    fun oneAuthorIsTakenAsIs() {
        val rows = listOf(
            row("t", "A", EditKind.TREE, 100f, 50f),
            row("h", "A", EditKind.HILL, -200f, 0f, r = 50.0, h = 30.0),
            row("v", "A", EditKind.VALLEY, 400f, 0f, r = 40.0, h = 12.0),
            row("p", "A", EditKind.POI, 0f, 300f, meta = EditMeta(sub = "wc", name = "WC")),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        assertEquals(2, m.points.size)
        val tree = m.points.first { it.kind == EditKind.TREE }
        near(100f, tree.x); near(50f, tree.y)
        assertEquals(1, tree.support)
        val poi = m.points.first { it.kind == EditKind.POI }
        assertEquals("wc", poi.sub)
        assertEquals("WC", poi.name)
        near(30f, m.heights.delta(-200f, 0f), 0.01f)
        near(-12f, m.heights.delta(400f, 0f), 0.01f)
        near(0f, m.heights.delta(0f, 1000f), 0.01f)
        assertTrue(m.rejected.isEmpty())
    }

    @Test
    fun deletedRowsAndVotesAreNotObjects() {
        val t = row("t", "A", EditKind.TREE, 0f, 0f)
        val gone = row("g", "A", EditKind.TREE, 500f, 0f, deleted = true)
        val m = EditConsensus.merge(listOf(t, gone, vote("B", t, 1)), enu, "A")
        assertEquals(1, m.points.size)
    }

    // ------------------------------------------------------------------ several authors

    @Test
    fun nearbyObjectsOfSeveralAuthorsBecomeOneAtTheAverage() {
        val rows = listOf(
            row("1", "A", EditKind.TREE, 0f, 0f),
            row("2", "B", EditKind.TREE, 6f, 0f),
            row("3", "C", EditKind.TREE, 3f, 6f),
            row("far", "B", EditKind.TREE, 200f, 0f),
            row("rock", "B", EditKind.ROCK, 1f, 1f),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        val trees = m.points.filter { it.kind == EditKind.TREE }
        assertEquals(2, trees.size)
        val merged = trees.first { it.ids.size == 3 }
        near(3f, merged.x); near(2f, merged.y)
        assertEquals(3, merged.support)
        assertEquals(3, merged.authors)
        assertEquals(1, m.points.count { it.kind == EditKind.ROCK })
    }

    @Test
    fun aDoubleTapOfOneAuthorCountsOnce() {
        val rows = listOf(
            row("1", "A", EditKind.TREE, 0f, 0f),
            row("2", "A", EditKind.TREE, 1f, 0f),
            row("3", "A", EditKind.TREE, 2f, 0f),
            row("4", "B", EditKind.TREE, 9f, 0f),
        )
        val p = EditConsensus.merge(rows, enu, "A").points.single()
        assertEquals(2, p.authors)
        assertEquals(2, p.support)
        // A's three taps on (nearly) the same spot average to x = 1, B says 9: the two AUTHORS meet in the middle
        near(5f, p.x)
    }

    @Test
    fun oneAuthorsNeighbouringObjectsStaySeparate() {
        // four trees in a row 10 m apart, two stations 30 m apart: deliberate, not duplicates
        val rows = listOf(
            row("t1", "A", EditKind.TREE, 0f, 0f),
            row("t2", "A", EditKind.TREE, 10f, 0f),
            row("t3", "A", EditKind.TREE, 20f, 0f),
            row("t4", "A", EditKind.TREE, 30f, 0f),
            row("s1", "A", EditKind.STATION, 0f, 500f, meta = EditMeta(sub = "top")),
            row("s2", "A", EditKind.STATION, 30f, 500f, meta = EditMeta(sub = "bottom")),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        val trees = m.points.filter { it.kind == EditKind.TREE }.sortedBy { it.x }
        assertEquals(4, trees.size)
        for (i in 0 until 4) near(10f * i, trees[i].x)
        val stations = m.points.filter { it.kind == EditKind.STATION }.sortedBy { it.x }
        assertEquals(2, stations.size)
        assertEquals("top", stations[0].sub)
        assertEquals("bottom", stations[1].sub)
        // another author's tree next to one of them still merges with it (and only with it)
        val m2 = EditConsensus.merge(rows + row("b", "B", EditKind.TREE, 12f, 0f), enu, "A")
        val t2 = m2.points.filter { it.kind == EditKind.TREE }
        assertEquals(4, t2.size)
        assertEquals(1, t2.count { it.authors == 2 })
        near(11f, t2.first { it.authors == 2 }.x)
    }

    @Test
    fun notesAreNeverMerged() {
        val rows = listOf(
            row("n1", "A", EditKind.NOTE, 0f, 0f, meta = EditMeta(text = "ice in the morning")),
            row("n2", "B", EditKind.NOTE, 5f, 0f, meta = EditMeta(text = "nice view")),
        )
        assertEquals(2, EditConsensus.merge(rows, enu, "A").points.size)
    }

    @Test
    fun thousandsOfObjectsMergeQuickly() {
        val rows = ArrayList<MapEditEntity>()
        // 6000 trees of three authors on a 20 m grid: none of them close enough to merge
        for (i in 0 until 6000) rows.add(row("t$i", "dev${i % 3}", EditKind.TREE, (i % 100) * 20f, (i / 100) * 20f))
        // and 300 spots where two authors agree
        for (i in 0 until 300) {
            rows.add(row("a$i", "A", EditKind.ROCK, 5000f + i * 30f, 0f))
            rows.add(row("b$i", "B", EditKind.ROCK, 5004f + i * 30f, 3f))
        }
        EditConsensus.merge(rows.subList(0, 200), enu, "A") // warm-up
        val t0 = System.nanoTime()
        val m = EditConsensus.merge(rows, enu, "A")
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(6000, m.points.count { it.kind == EditKind.TREE })
        val rocks = m.points.filter { it.kind == EditKind.ROCK }
        assertEquals(300, rocks.size)
        assertTrue(rocks.all { it.authors == 2 })
        assertTrue("merge of ${rows.size} rows took $ms ms", ms < 1500)
    }

    @Test
    fun aNarrowBrushedValleyReachesItsDepthOnTheCentreline() {
        val line = floatArrayOf(0f, 0f, 200f, 0f)
        val rows = listOf(
            row("v", "A", EditKind.AREA, 100f, 0f, r = 6.0, h = -8.0, pts = line, meta = EditMeta(sub = AreaSub.VALLEY)),
        )
        val src = EditConsensus.merge(rows, enu, "A").heights.sources.single()
        // full cover on the centreline, sloping away to nothing; never narrower than the mesh can show
        near(1f, src.cover(100f, 0f), 0.001f)
        assertTrue(src.cover(100f, 5f) > 0.5f)
        near(0f, src.cover(100f, 16f), 0.001f)
        near(0f, src.cover(100f, -40f), 0.001f)
        // (what the smoothing of the surface takes away from a narrow trench is added beforehand)
        assertTrue(src.gain > 1.5f)
        val wide = listOf(
            row("w", "A", EditKind.AREA, 100f, 0f, r = 80.0, h = -8.0, pts = line, meta = EditMeta(sub = AreaSub.VALLEY)),
        )
        val m = EditConsensus.merge(wide, enu, "A")
        near(-8f, m.heights.delta(100f, 0f), 0.01f)
        near(-4f, m.heights.delta(100f, 40f), 0.05f)
        val b = FloatArray(4)
        src.bounds(b)
        assertTrue(b[2] <= -15f && b[3] >= 15f)
    }

    @Test
    fun oneDegenerateRecordDoesNotBlankTheLayer() {
        // a stroke whose points all coincide (two taps on one spot, stored with 6 decimals), "closed"
        // so that its outline is drawn on every build, and selected on top of that
        val spot = floatArrayOf(50f, 50f, 50f, 50f)
        val rows = listOf(
            row("bad", "B", EditKind.AREA, 50f, 50f, r = 20.0, pts = spot, meta = EditMeta(sub = AreaSub.CLOSED)),
            row("badPiste", "B", EditKind.PISTE, 50f, 80f, r = 12.0, pts = floatArrayOf(50f, 80f, 50f, 80f), meta = EditMeta(sub = "red")),
            row("tree", "A", EditKind.TREE, 0f, 0f),
            row("forest", "A", EditKind.AREA, 300f, 300f, pts = square(200f, 200f, 400f, 400f), meta = EditMeta(sub = AreaSub.FOREST)),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        assertEquals(3, m.areas.size + m.pistes.size)
        val hf = HeightField()
        for (sel in listOf<String?>(null, "bad", "badPiste")) {
            val scene = EditModel.build(m, rows, enu, hf, 100f, sel, true, 1.5f)
            assertTrue("trees are drawn (selected: $sel)", scene.forestFloats > scene.treeVerts * 7 * 50)
            assertTrue("outlines are drawn (selected: $sel)", scene.ribbonFloats > 0)
        }
    }

    @Test
    fun aBigForestIsPlantedAllOver() {
        val rows = listOf(
            row("forest", "A", EditKind.AREA, 350f, 350f, pts = square(0f, 0f, 700f, 700f), meta = EditMeta(sub = AreaSub.FOREST)),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        val scene = EditModel.build(m, rows, enu, HeightField(), 100f, null, false, 1.5f)
        val stride = scene.treeVerts * 7
        val n = scene.forestFloats / stride
        assertTrue("trees: $n", n in 1000..1900)
        var north = 0
        var south = 0
        for (i in 0 until n) {
            val y = scene.forest[i * stride + 1]
            if (y > 520f) north++
            if (y < 180f) south++
        }
        // the northern quarter has as many trees as the southern one (it used to have none)
        assertTrue("north $north, south $south", north > south * 0.8f && south > north * 0.8f && north > 150)
    }

    @Test
    fun aFarAwaySuggestionDoesNotCostResolution() {
        // data 8 x 6 km on the 10 m grid; alone it gets a 10 m mesh and a 5 m piste texture
        val data = intArrayOf(0, 799, 0, 599)
        val alone = TerrainBuilder.rasterQuality(data, 10f, 300f, 10f)
        near(10f, alone[0], 0.001f)
        // a parking pin 5 km to the south-west would make the raster 13 x 11 km: coarser for everybody
        val far = floatArrayOf(-5000f, -5000f)
        val naive = TerrainBuilder.rasterQuality(intArrayOf(-500, 799, -500, 599), 10f, 300f, 10f)
        assertTrue(naive[0] > alone[0] || naive[1] > alone[1])
        val box = TerrainBuilder.seedBox(data, far, 10f, 300f, 10_000f, 10f)
        val got = TerrainBuilder.rasterQuality(box, 10f, 300f, 10f)
        near(alone[0], got[0], 0.001f)
        near(alone[1], got[1], 0.001f)
        // a suggestion just outside the data still extends the surface
        val nearBox = TerrainBuilder.seedBox(data, floatArrayOf(-150f, 3000f), 10f, 300f, 10_000f, 10f)
        assertEquals(-15, nearBox[0])
        val q = TerrainBuilder.rasterQuality(nearBox, 10f, 300f, 10f)
        near(alone[0], q[0], 0.001f)
        near(alone[1], q[1], 0.001f)
    }

    @Test
    fun heightsOfSeveralAuthorsAreAveragedOnlyWhereTheyOverlap() {
        val rows = listOf(
            row("a", "A", EditKind.HILL, 0f, 0f, r = 60.0, h = 20.0),
            row("b", "B", EditKind.HILL, 0f, 0f, r = 60.0, h = 40.0),
            row("c", "B", EditKind.HILL, 2000f, 0f, r = 60.0, h = 50.0),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        near(30f, m.heights.delta(0f, 0f), 0.01f)
        // B's other hill is far from anything A said: A does not dilute it
        near(50f, m.heights.delta(2000f, 0f), 0.01f)
    }

    @Test
    fun hillAndValleyOfTwoAuthorsCancelOut() {
        val rows = listOf(
            row("a", "A", EditKind.HILL, 0f, 0f, r = 60.0, h = 20.0),
            row("b", "B", EditKind.VALLEY, 0f, 0f, r = 60.0, h = 20.0),
        )
        near(0f, EditConsensus.merge(rows, enu, "A").heights.delta(0f, 0f), 0.01f)
    }

    @Test
    fun areaWithDepthLowersTheGroundInsideOnly() {
        val rows = listOf(
            row("v", "A", EditKind.AREA, 100f, 100f, h = -15.0, pts = square(0f, 0f, 200f, 200f), meta = EditMeta(sub = AreaSub.VALLEY)),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        near(-15f, m.heights.delta(100f, 100f), 0.01f)
        near(0f, m.heights.delta(-5f, 100f), 0.01f)
        val edge = m.heights.delta(4f, 100f)
        assertTrue("soft edge, was $edge", edge < 0f && edge > -15f)
    }

    @Test
    fun stationRoleAndNameAreTheMajority() {
        val rows = listOf(
            row("1", "A", EditKind.STATION, 0f, 0f, meta = EditMeta(sub = "bottom", name = "Base")),
            row("2", "B", EditKind.STATION, 10f, 0f, meta = EditMeta(sub = "top", name = "Summit")),
            row("3", "C", EditKind.STATION, 20f, 0f, meta = EditMeta(sub = "top", name = "Summit")),
        )
        val p = EditConsensus.merge(rows, enu, "A").points.single()
        assertEquals("top", p.sub)
        assertEquals("Summit", p.name)
        near(10f, p.x)
    }

    @Test
    fun tieIsBrokenByTheNewestSuggestion() {
        val rows = listOf(
            row("1", "A", EditKind.STATION, 0f, 0f, meta = EditMeta(sub = "bottom")),
            row("2", "B", EditKind.STATION, 4f, 0f, meta = EditMeta(sub = "mid")),
        )
        assertEquals("mid", EditConsensus.merge(rows, enu, "A").points.single().sub)
    }

    @Test
    fun differentPlacesOnTheSameSpotStaySeparate() {
        val rows = listOf(
            row("1", "A", EditKind.POI, 0f, 0f, meta = EditMeta(sub = "restaurant")),
            row("2", "B", EditKind.POI, 5f, 0f, meta = EditMeta(sub = "wc")),
            row("3", "C", EditKind.POI, 8f, 0f, meta = EditMeta(sub = "restaurant")),
        )
        val pts = EditConsensus.merge(rows, enu, "A").points
        assertEquals(2, pts.size)
        assertEquals(2, pts.first { it.sub == "restaurant" }.support)
    }

    @Test
    fun liftsWithTheSameEndsAreOneLift() {
        val rows = listOf(
            row("1", "A", EditKind.LIFT, 0f, 0f, pts = floatArrayOf(0f, 0f, 0f, 800f), meta = EditMeta(sub = "chair", name = "Sun")),
            row("2", "B", EditKind.LIFT, 20f, 0f, pts = floatArrayOf(20f, 10f, 30f, 400f, 40f, 820f), meta = EditMeta(sub = "gondola", name = "Sun")),
            row("3", "C", EditKind.LIFT, 10f, 0f, pts = floatArrayOf(10f, 5f, 20f, 810f), meta = EditMeta(sub = "gondola")),
            row("other", "C", EditKind.LIFT, 900f, 0f, pts = floatArrayOf(900f, 0f, 900f, 500f), meta = EditMeta(sub = "tbar")),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        assertEquals(2, m.lifts.size)
        val l = m.lifts.first { it.ids.size == 3 }
        assertEquals("gondola", l.sub)
        assertEquals("Sun", l.name)
        assertEquals(3, l.support)
        val n = l.pts.size / 2
        near(10f, l.pts[0]); near(5f, l.pts[1])
        near(20f, l.pts[n * 2 - 2]); near(810f, l.pts[n * 2 - 1])
        assertEquals("tbar", m.lifts.first { it.ids.size == 1 }.sub)
    }

    @Test
    fun pistesWithTheSameNameShareTheMajorityDifficulty() {
        val line = floatArrayOf(0f, 0f, 0f, -300f)
        val rows = listOf(
            row("1", "A", EditKind.PISTE, 0f, 0f, r = 10.0, pts = line, meta = EditMeta(sub = "blue", name = "Mur")),
            row("2", "B", EditKind.PISTE, 50f, 0f, r = 10.0, pts = line, meta = EditMeta(sub = "red", name = "mur ")),
            row("3", "C", EditKind.PISTE, 90f, 0f, r = 10.0, pts = line, meta = EditMeta(sub = "red", name = "MUR")),
            row("4", "C", EditKind.PISTE, 400f, 0f, r = 10.0, pts = line, meta = EditMeta(sub = "green")),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        assertEquals(4, m.pistes.size)
        assertEquals(3, m.pistes.count { it.sub == "red" })
        assertEquals(1, m.pistes.count { it.sub == "green" })
    }

    @Test
    fun contradictingAreasAreSettledPerSpotByTheMajority() {
        val rows = listOf(
            row("f1", "A", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 100f, 100f), meta = EditMeta(sub = AreaSub.FOREST)),
            row("f2", "B", EditKind.AREA, 50f, 50f, pts = square(10f, 0f, 110f, 100f), meta = EditMeta(sub = AreaSub.FOREST)),
            row("r1", "C", EditKind.AREA, 90f, 50f, pts = square(60f, 0f, 200f, 100f), meta = EditMeta(sub = AreaSub.ROCK)),
            // a different group never competes: ice can lie on a forest road
            row("i1", "C", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 200f, 100f), meta = EditMeta(sub = AreaSub.ICE)),
        )
        val m = EditConsensus.merge(rows, enu, "A")
        val f = m.areaField
        assertEquals(AreaSub.FOREST, f.subAt(0, 80f, 50f))  // 2 forest against 1 rock
        assertEquals(AreaSub.ROCK, f.subAt(0, 150f, 50f))   // only C spoke
        assertEquals(AreaSub.FOREST, f.subAt(0, 30f, 50f))
        assertEquals(AreaSub.ICE, f.subAt(1, 80f, 50f))
        assertNull(f.subAt(0, 500f, 500f))
        val rock = m.areas.indexOfFirst { it.sub == AreaSub.ROCK }
        assertFalse(f.wins(rock, 80f, 50f))
        assertTrue(f.wins(rock, 150f, 50f))
    }

    @Test
    fun oneAuthorPaintingTwiceIsStillOneVoice() {
        val rows = listOf(
            row("f1", "A", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 100f, 100f), meta = EditMeta(sub = AreaSub.FOREST)),
            row("f2", "A", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 100f, 100f), meta = EditMeta(sub = AreaSub.FOREST)),
            row("r1", "B", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 100f, 100f), meta = EditMeta(sub = AreaSub.ROCK)),
        )
        // one against one: the newer statement holds
        assertEquals(AreaSub.ROCK, EditConsensus.merge(rows, enu, "A").areaField.subAt(0, 50f, 50f))
    }

    // ------------------------------------------------------------------ votes

    @Test
    fun confirmationAddsWeightAndDisputesCanReject() {
        val tree = row("t", "A", EditKind.TREE, 0f, 0f)
        val hut = row("p", "A", EditKind.POI, 300f, 0f, meta = EditMeta(sub = "restaurant"))
        val rows = listOf(tree, hut, vote("B", tree, 1), vote("C", tree, 1), vote("B", hut, -1), vote("C", hut, -1))
        val m = EditConsensus.merge(rows, enu, "B")
        assertEquals(1, m.points.size)
        assertEquals(3, m.points.single().support)
        assertEquals(setOf("p"), m.rejected)
        val t = m.tallyOf("t")
        assertEquals(2, t.up); assertEquals(0, t.down); assertEquals(1, t.mine)
        assertEquals(-1, m.tallyOf("p").mine)
        assertTrue(m.tallyOf("p").rejected)
    }

    @Test
    fun oneDisputeAgainstTheAuthorIsATieAndKeepsTheSuggestion() {
        val tree = row("t", "A", EditKind.TREE, 0f, 0f)
        val m = EditConsensus.merge(listOf(tree, vote("B", tree, -1)), enu, "A")
        assertEquals(1, m.points.size)
        assertFalse(m.tallyOf("t").rejected)
        assertEquals(1, m.tallyOf("t").down)
    }

    @Test
    fun aDisputedHillCountsLessThanAConfirmedOne() {
        val a = row("a", "A", EditKind.HILL, 0f, 0f, r = 60.0, h = 10.0)
        val b = row("b", "B", EditKind.HILL, 0f, 0f, r = 60.0, h = 40.0)
        val rows = listOf(a, b, vote("C", b, 1), vote("D", b, 1))
        // A weighs 1, B weighs 3: (10 + 3 * 40) / 4
        near(32.5f, EditConsensus.merge(rows, enu, "A").heights.delta(0f, 0f), 0.01f)
    }

    @Test
    fun votesOnOwnSuggestionAndOnMissingTargetsAreIgnoredAndTheNewestVoteCounts() {
        val tree = row("t", "A", EditKind.TREE, 0f, 0f)
        val self = vote("A", tree, 1)
        val first = vote("B", tree, -1)
        val changedMind = first.copy(timeMs = clock++, heightDeltaM = 1.0)
        val orphan = vote("B", row("nowhere", "A", EditKind.TREE, 0f, 0f), -1)
        val m = EditConsensus.merge(listOf(tree, self, first, changedMind, orphan), enu, "B")
        val t = m.tallyOf("t")
        assertEquals(1, t.up)
        assertEquals(0, t.down)
        assertEquals(2, m.points.single().support)
    }

    // ------------------------------------------------------------------ geometry + selection

    @Test
    fun shapes() {
        val poly = Shape(square(0f, 0f, 100f, 50f), 0f)
        assertTrue(poly.contains(50f, 25f))
        assertFalse(poly.contains(150f, 25f))
        near(-25f, poly.dist(50f, 25f))
        near(10f, poly.dist(110f, 25f))
        assertEquals(1f, poly.mask(50f, 25f, 10f), 1e-6f)
        assertEquals(0f, poly.mask(101f, 25f, 10f), 1e-6f)
        val stroke = Shape(floatArrayOf(0f, 0f, 100f, 0f), 10f)
        assertTrue(stroke.contains(50f, 9f))
        assertFalse(stroke.contains(50f, 11f))
        assertTrue(stroke.contains(-9f, 0f))
        val dab = Shape(floatArrayOf(5f, 5f), 20f)
        assertTrue(dab.valid)
        assertTrue(dab.contains(20f, 5f))
        assertFalse(Shape(floatArrayOf(0f, 0f, 1f, 1f), 0f).valid)
        // a wiggly line of 101 points collapses to its two ends
        val wig = FloatArray(202) { i -> if (i % 2 == 0) (i / 2).toFloat() else if ((i / 2) % 2 == 0) 0.1f else -0.1f }
        assertEquals(4, Shape.simplify(wig, 101, 0.5f).size)
    }

    @Test
    fun selectionPrefersTheObjectOverTheAreaUnderIt() {
        val area = row("area", "A", EditKind.AREA, 50f, 50f, pts = square(0f, 0f, 100f, 100f), meta = EditMeta(sub = AreaSub.FOREST))
        val poi = row("poi", "B", EditKind.POI, 50f, 50f, meta = EditMeta(sub = "wc"))
        val lift = row("lift", "B", EditKind.LIFT, 0f, 200f, pts = floatArrayOf(0f, 200f, 300f, 200f))
        val rows = listOf(area, poi, lift, vote("B", area, 1))
        assertEquals("poi", EditConsensus.findNear(rows, enu, 52f, 51f, 15f)!!.editId)
        assertEquals("area", EditConsensus.findNear(rows, enu, 10f, 90f, 15f)!!.editId)
        assertEquals("lift", EditConsensus.findNear(rows, enu, 150f, 208f, 15f)!!.editId)
        assertNull(EditConsensus.findNear(rows, enu, 600f, 600f, 15f))
        assertNotNull(EditConsensus.findNear(rows, enu, 52f, 51f, 15f) { it.kind == EditKind.AREA })
    }

    @Test
    fun overlaySignatureFollowsTheHeightsNotTheOrder() {
        val a = row("a", "A", EditKind.HILL, 0f, 0f, r = 60.0, h = 20.0)
        val b = row("b", "B", EditKind.TREE, 500f, 0f)
        val s1 = EditConsensus.merge(listOf(a, b), enu, "A").heights.signature
        val s2 = EditConsensus.merge(listOf(b, a), enu, "A").heights.signature
        val s3 = EditConsensus.merge(listOf(a.copy(heightDeltaM = 21.0), b), enu, "A").heights.signature
        val s4 = EditConsensus.merge(listOf(a, b, row("c", "B", EditKind.TREE, 3000f, 0f)), enu, "A").heights.signature
        assertEquals(s1, s2)
        assertTrue(s1 != s3)
        assertTrue("a suggestion on new ground extends the surface", s1 != s4)
        assertTrue(EditConsensus.merge(listOf(b), enu, "A").heights.seeds.isNotEmpty())
    }
}
