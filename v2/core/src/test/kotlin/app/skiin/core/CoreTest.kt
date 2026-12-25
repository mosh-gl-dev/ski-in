package app.skiin.core

import app.skiin.core.rec.Fix
import app.skiin.core.rec.MinuteLog
import app.skiin.core.rec.RecFormat
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class CoreTest {
    private fun fix(t: Long, acc: Float, provider: String = "gps") =
        Fix(t, t * 1_000_000, 46.9675651, 10.3428812, 2300.5, acc, 4f, 12.25f, null, 181f, provider, 771.123f, 80, false)

    @Test
    fun pointLineMatchesTheFirstAppFormat() {
        assertEquals(
            "P,dev,1000,1000000000,46.9675651,10.3428812,2300.5,,8,4,12.25,,181,gps,771.123,80,0",
            RecFormat.point("dev", fix(1000, 8f)),
        )
        assertEquals("E,dev,5,DOZE,\"a,b\"", RecFormat.event("dev", 5, "DOZE", "a,b"))
    }

    @Test
    fun usableNeedsSatellitesAndAccuracy() {
        assertTrue(fix(0, 25f).usable)
        assertFalse(fix(0, 25.5f).usable)
        assertFalse(fix(0, 10f, "network").usable)
    }

    @Test
    fun minuteLogCountsFiveSecondWindows() {
        val log = MinuteLog()
        val t0 = 1_700_000_040_000L // a whole minute
        for (s in 0 until 60) log.onFix(fix(t0 + s * 1000L, if (s < 30) 8f else 300f))
        log.onSecond(t0 + 59_000, screenOff = true, doze = false, powerSaveOn = true)
        log.onFix(fix(t0 + 60_000, 8f))
        val rows = log.snapshot()
        assertEquals(2, rows.size)
        val done = rows[1]
        assertEquals(60, done.points)
        assertEquals(30, done.usable)
        assertEquals(6, done.windows)
        assertFalse(done.onTarget)
        assertTrue(done.powerSave)
        assertEquals(1, rows[0].windows)
    }

    @Test
    fun ischglDocumentLoads() {
        val f = File("../app/src/main/assets/maps/3e67d6a45d39.doc.json")
        val doc = SiteDocParser.parse(f.readText(Charsets.UTF_8))
        assertEquals("ischgl", doc.key)
        assertEquals(45, doc.lifts.size)
        assertEquals(85 + 74, doc.runs.size)
        assertEquals(79, doc.places.size)
        assertTrue(doc.runs.any { it.ref == "1" && it.grade == Grade.RED && it.lines.size > 5 })
        val b = doc.bounds
        assertTrue(b[2] - b[0] > 5000 && b[3] - b[1] > 5000)
        // the origin maps to 0,0
        assertEquals(0.0, doc.east(doc.originLon), 1e-6)
        assertEquals(111.2, doc.north(doc.originLat + 0.001), 1e-6)
    }

    @Test
    fun aTypoIsReportedWithItsId() {
        val bad = """{"doc":"sitedoc/1","frame":{"origin_ll":[46.9,10.3]},"objects":{
            "run:7":{"kind":"run","props":{"grade":"redd"},"segs":[{"id":"run:7/s01","line":[[0,0],[5,5]]}]}}}"""
        try {
            SiteDocParser.parse(bad)
            fail("expected an error")
        } catch (e: SiteDocError) {
            assertTrue(e.message!!.contains("run:7") && e.message!!.contains("redd"))
        }
        try {
            SiteDocParser.parse("{\"doc\":\"sitedoc/1\",")
            fail("expected an error")
        } catch (e: SiteDocError) {
            assertTrue(e.message!!.startsWith("JSON"))
        }
    }
}
