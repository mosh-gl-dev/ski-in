package app.skiin.core.trips

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** The one-time import: a recording of many days becomes the lines of each day, untouched. */
class RecSplitTest {
    private val vienna = ZoneId.of("Europe/Vienna")
    private fun at(d: String, h: Int, m: Int = 0) = Days.at(LocalDate.parse(d), h, m)

    @Test
    fun everyRecordGoesToItsDayAsItWasWritten() {
        val lines = listOf(
            "H,1,dev,,${at("2026-12-15", 8)},1.0",
            "P,dev,${at("2026-12-15", 9)},1,46.97,10.29,2000,,5,3,1,,90,gps,780.5,80,0",
            "E,dev,${at("2026-12-15", 9, 1)},DOZE,on",
            "P,dev,${at("2026-12-15", 23, 59)},2,46.97,10.29,2000,,5,3,1,,90,gps,780.5,80,0",
            "P,dev,${at("2026-12-16", 0, 0)},3,46.97,10.29,2000,,5,3,1,,90,gps,780.5,80,0",
            "B,dev,${at("2026-12-16", 0, 1)},4,780.4",
            "",
            "X,what",
            "P,dev,notatime,5,46.97,10.29",
            "garbage",
        )
        val out = LinkedHashMap<LocalDate, ArrayList<String>>()
        val split = RecSplit(vienna)
        split.split(lines.asSequence()) { d, l -> out.getOrPut(d) { ArrayList() }.add(l) }
        assertEquals(listOf("2026-12-15", "2026-12-16"), out.keys.map { it.toString() })
        // the header of the file opens every day
        assertEquals(listOf(lines[0], lines[1], lines[2], lines[3]), out[LocalDate.parse("2026-12-15")])
        assertEquals(listOf(lines[0], lines[4], lines[5]), out[LocalDate.parse("2026-12-16")])
        assertEquals(mapOf(LocalDate.parse("2026-12-15") to 3, LocalDate.parse("2026-12-16") to 2), split.days)
        assertEquals(3, split.skipped)
    }

    @Test
    fun theDayIsThatOfTheGivenClock() {
        val line = "P,dev,${at("2026-12-15", 23, 30)},1,46.97,10.29,2000,,5,3,1,,90,gps,780.5,80,0"
        fun dayIn(zone: String): String {
            var day = ""
            RecSplit(ZoneId.of(zone)).split(sequenceOf(line)) { d, _ -> day = d.toString() }
            return day
        }
        assertEquals("2026-12-15", dayIn("Europe/Vienna"))
        assertEquals("2026-12-16", dayIn("Asia/Jerusalem"))
    }

    @Test
    fun aQuotedDeviceNameDoesNotMoveTheTime() {
        val t = at("2026-12-15", 9)
        var n = 0
        RecSplit(vienna).split(sequenceOf("P,\"my, \"\"phone\"\"\",$t,1,46.97,10.29,2000,,5,3,1,,90,gps,780.5,80,0")) { d, _ ->
            assertEquals("2026-12-15", d.toString())
            n++
        }
        assertEquals(1, n)
    }
}
