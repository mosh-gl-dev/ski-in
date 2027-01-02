package app.skiin.core.transfer

import app.skiin.core.avatar.Avatar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** The hotel of each holiday in the export file and in the backup. Made-up sites and places only. */
class HotelsTest {
    private val d15 = LocalDate.of(2030, 1, 15)
    private val d16 = LocalDate.of(2030, 1, 16)
    private val d17 = LocalDate.of(2030, 1, 17)
    private val head = "format=skiin-export\nversion=1\ncreated=2030-01-20\napp=2.0.0\nrules=1\n"
    private val a = HotelPoint("s1", "place:alpenhaus", 1_900_000_000_000L)
    private val b = HotelPoint("s2", "place:chalet", 1_900_000_500_000L)

    // ---- the export file

    @Test
    fun theHotelsGoIntoTheFileAndComeBack() {
        val m = Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 1, listOf(ExportDay(d16, "s1", 7), ExportDay(d17, "s2", 9)), hotels = listOf(b, a))
        val text = SkiinFile.manifestText(m)
        assertTrue(text.contains("hotel=s1,1900000000000,place:alpenhaus\n"))
        assertTrue(text.contains("hotel=s2,1900000500000,place:chalet\n"))
        val back = SkiinFile.parseManifest(text)
        assertEquals(listOf(a, b), back.hotels)
        assertEquals(m.days.sortedBy { it.date }, back.days)
        // and through the whole zip
        val out = ByteArrayOutputStream()
        SkiinFile.write(out, m, { sequenceOf("P,x,1000,1,45.1,7.2,2000,,5,3,4,,90,gps,800,77,0") })
        assertEquals(listOf(a, b), SkiinFile.readManifest(ByteArrayInputStream(out.toByteArray())).hotels)
        assertEquals(listOf(a, b), SkiinFile.read(ByteArrayInputStream(out.toByteArray()), { _, lines -> lines.toList() }).hotels)
        // the hotels did not change the version: an app from before them reads the file and skips the lines
        assertEquals(1, TransferRules.FORMAT_VERSION)
        assertEquals(1, back.version)
    }

    @Test
    fun anOldFileWithoutHotelsStillReads() {
        // exactly what the app wrote before the hotels were part of the file
        val old = head + "avatar=${Avatar.DEFAULT.encode()}\navatar_t=42\nday=2030-01-16,s1,119000\n"
        val m = SkiinFile.parseManifest(old)
        assertTrue(m.hotels.isEmpty())
        assertEquals(Avatar.DEFAULT, m.avatar)
        assertEquals(listOf(d16), m.days.map { it.date })
        // and a phone without a hotel writes the same text as before
        assertEquals(old, SkiinFile.manifestText(m))
        assertFalse(SkiinFile.manifestText(m).contains("hotel"))
    }

    @Test
    fun aNewFileReadsOnAReaderFromBeforeTheHotels() {
        // what a reader from before the hotels did with the table of contents: the keys it knows, first of each
        val text = SkiinFile.manifestText(Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 1, listOf(ExportDay(d16, "s1", 7)), Avatar.DEFAULT, 42L, listOf(a)))
        val kv = text.lineSequence().filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }.toList()
        val known = setOf("format", "version", "created", "app", "rules", "avatar", "avatar_t", "day")
        assertEquals(listOf("hotel"), kv.map { it.first }.filter { it !in known }.distinct())
        assertEquals("1", kv.first { it.first == "version" }.second)
        // a day line is as it was: three fields, the date first
        assertEquals(listOf("2030-01-16,s1,7"), kv.filter { it.first == "day" }.map { it.second })
        assertEquals(Avatar.DEFAULT.encode(), kv.first { it.first == "avatar" }.second)
    }

    @Test
    fun aHotelLineThatCannotBeReadIsSkippedNotABrokenFile() {
        val m = SkiinFile.parseManifest(
            head + "hotel=\nhotel=s1\nhotel=s1,soon,place:x\nhotel=,5,place:x\nhotel=s1,5,\nhotel=s3,-4,place:a,b\nday=2030-01-16,s1,5\n",
        )
        // the place comes last, so a comma in it is part of it; a time below zero is "not known"
        assertEquals(listOf(HotelPoint("s3", "place:a,b", 0L)), m.hotels)
        assertEquals(1, m.days.size)
    }

    @Test
    fun oneHotelASiteTheLaterMarking() {
        val later = a.copy(place = "place:other", savedMs = a.savedMs + 1)
        val m = SkiinFile.parseManifest(head + "hotel=${Hotels.value(a)}\nhotel=${Hotels.value(later)}\n")
        assertEquals(listOf(later), m.hotels)
        // what cannot be written is left out of the file
        val bad = listOf(HotelPoint("", "p", 1), HotelPoint("s,1", "p", 1), HotelPoint("s", "", 1), HotelPoint("s", "p\nday=2030-01-01,x,1", 1), HotelPoint("s", "x".repeat(Hotels.MAX_ID + 1), 1))
        val text = SkiinFile.manifestText(Manifest(1, d16, "2", 1, emptyList(), hotels = bad))
        assertFalse(text.contains("hotel"))
        assertFalse(text.contains("day="))
    }

    // ---- merging on the phone

    @Test
    fun importKeepsTheLaterMarkingAndTakesNothingAway() {
        val mine = listOf(a)
        // another site is added, the phone's own stays
        assertEquals(listOf(a, b), Hotels.merge(mine, listOf(b)))
        // the same site: the later marking
        val later = a.copy(place = "place:new", savedMs = a.savedMs + 1)
        assertEquals(listOf(later), Hotels.merge(mine, listOf(later)))
        assertEquals(listOf(later), Hotels.merge(listOf(later), mine))
        // the same time: the phone's own
        assertEquals(mine, Hotels.merge(mine, listOf(a.copy(place = "place:new"))))
        // a file without hotels changes nothing
        assertEquals(mine, Hotels.merge(mine, emptyList()))
        assertEquals(a, Hotels.of(listOf(a, b), "s1"))
        assertNull(Hotels.of(listOf(a, b), "s9"))
    }

    @Test
    fun markingAPlace() {
        val one = Hotels.marked(emptyList(), "s1", "place:x", 100)
        assertEquals(listOf(HotelPoint("s1", "place:x", 100)), one)
        // the same place again keeps the first time
        assertEquals(one, Hotels.marked(one, "s1", "place:x", 900))
        // another place of the site takes its place; another site is added
        assertEquals(listOf(HotelPoint("s1", "place:y", 900)), Hotels.marked(one, "s1", "place:y", 900))
        assertEquals(2, Hotels.marked(one, "s2", "place:x", 900).size)
        // a marking is never "not known", so it wins over a point without a time
        assertEquals(1L, Hotels.marked(emptyList(), "s1", "place:x", 0).single().savedMs)
        assertEquals(one, Hotels.marked(one, "", "place:x", 5))
        assertEquals(listOf(a, b), Hotels.decode(Hotels.encode(listOf(b, a))))
        assertTrue(Hotels.decode(null).isEmpty())
        assertTrue(Hotels.decode("nothing\n\n").isEmpty())
    }

    // ---- the backup: the hotel is the first line of a day's copy

    @Test
    fun theHotelLineOfADayIsNoRecordingLine() {
        val line = Hotels.dayLine(a)!!
        assertEquals("#hotel=s1,1900000000000,place:alpenhaus", line)
        // a reader from before the hotels keeps only recording lines, so it drops this one
        assertFalse(RecLines.isRecord(line))
        assertNull(RecLines.time(line))
        assertEquals(a, Hotels.ofDayLine(line))
        assertNull(Hotels.ofDayLine("P,x,1000,1,45.1,7.2"))
        assertNull(Hotels.ofDayLine("#hotel=broken"))
        assertNull(Hotels.dayLine(HotelPoint("", "p", 1)))
    }

    @Test
    fun aDayOfTheBackupComesDownWithoutItsHotelLine() {
        val rec = listOf("H,1,,,1000,2.0.0", "P,1000,1,45.1,7.2,2000,,5,3,4,,90,gps,800,77,0")
        val found = ArrayList<HotelPoint>()
        val lines = Hotels.tap(lines = (listOf(Hotels.dayLine(a)!!) + rec + "#hotel=broken").asSequence(), onHotel = { found.add(it) })
        // nothing is told before the lines are read
        assertTrue(found.isEmpty())
        assertEquals(rec, lines.toList())
        assertEquals(listOf(a), found)
        // an old copy without the line is as it was
        assertEquals(rec, Hotels.tap(lines = rec.asSequence(), onHotel = { found.add(it) }).toList())
        assertEquals(1, found.size)
    }

    @Test
    fun aHotelMarkedAfterItsDaysWereBackedUpSendsTheLastDayAgain() {
        val days = listOf(ExportDay(d15, "s1", 1), ExportDay(d16, "s1", 1), ExportDay(d17, "s2", 1))
        val all = setOf(d15, d16, d17)
        // nothing was sent yet and nothing goes up: the last day of each site carries its hotel
        assertEquals(listOf(d16, d17), Hotels.resend(listOf(a, b), emptyMap(), days, emptySet(), all))
        // a day of the site goes up anyway: it carries the hotel, nothing more is sent
        assertEquals(listOf(d17), Hotels.resend(listOf(a, b), emptyMap(), days, setOf(d15), all))
        // sent already, with a day that is still there
        val sent = mapOf("s1" to Hotels.carried(d16, a), "s2" to Hotels.carried(d17, b))
        assertTrue(Hotels.resend(listOf(a, b), sent, days, emptySet(), all).isEmpty())
        // the hotel was marked again
        val moved = a.copy(place = "place:new", savedMs = a.savedMs + 5)
        assertEquals(listOf(d16), Hotels.resend(listOf(moved, b), sent, days, emptySet(), all))
        // the day that carried it was deleted: another day of the site carries it
        assertEquals(listOf(d15), Hotels.resend(listOf(a, b), sent, days.filter { it.date != d16 }, emptySet(), all))
        // a copy that another phone backed up is never sent over for a hotel
        assertEquals(listOf(d15), Hotels.resend(listOf(a), emptyMap(), days, emptySet(), setOf(d15)))
        assertTrue(Hotels.resend(listOf(a), emptyMap(), days, emptySet(), emptySet()).isEmpty())
        // a hotel of a site without a ski day has no day to go with
        assertTrue(Hotels.resend(listOf(HotelPoint("s9", "place:x", 5)), emptyMap(), days, emptySet(), all).isEmpty())
    }

    // ---- the fixes of wave 7

    @Test
    fun aPlaceMarkedAfterTheClockWasSetBackIsStillTheLaterOne() {
        // the clock was ahead when x was marked; y is marked after it was set right
        val ahead = Hotels.marked(emptyList(), "s1", "place:x", 5_000_000)
        val now = Hotels.marked(ahead, "s1", "place:y", 1_000)
        assertEquals(listOf(HotelPoint("s1", "place:y", 5_000_001)), now)
        // the old marking still in another day's copy or an older file does not come back
        assertEquals(now, Hotels.merge(now, ahead))
        assertEquals(now, Hotels.merge(ahead, now))
        // a clock that runs right stamps the marking with its own time
        assertEquals(9_000_000L, Hotels.marked(ahead, "s1", "place:y", 9_000_000).single().savedMs)
        // the last time there is has nothing after it: the marking is still taken
        val end = listOf(HotelPoint("s1", "place:x", Long.MAX_VALUE))
        assertEquals("place:y", Hotels.marked(end, "s1", "place:y", 1_000).single().place)
    }

    @Test
    fun aHotelFromBeforeTheSitesIsFiledWithoutATime() {
        val one = Hotels.adopted(emptyList(), "s1", "place:old")
        assertEquals(listOf(HotelPoint("s1", "place:old", 0)), one)
        // it is written and read like any other
        assertEquals(one, Hotels.decode(Hotels.encode(one)))
        // every real marking is later: on the phone, in a file, in the backup
        assertEquals(listOf(HotelPoint("s1", "place:new", 1)), Hotels.merge(one, listOf(HotelPoint("s1", "place:new", 1))))
        assertEquals("place:new", Hotels.marked(one, "s1", "place:new", 700).single().place)
        // a site that has a hotel keeps it, and a place known at another site is not filed twice
        assertEquals(listOf(a), Hotels.adopted(listOf(a), "s1", "place:old"))
        assertEquals(listOf(a), Hotels.adopted(listOf(a), "s2", a.place))
        assertEquals(listOf(a, HotelPoint("s2", "place:old", 0)), Hotels.adopted(listOf(a), "s2", "place:old"))
        assertTrue(Hotels.adopted(emptyList(), "", "place:old").isEmpty())
        assertTrue(Hotels.adopted(emptyList(), "s1", "").isEmpty())
    }

    @Test
    fun noMoreHotelsThanTheLimit() {
        val many = (1..500).map { HotelPoint("x$it", "p", it.toLong()) }
        // the ones marked last stay
        val cut = Hotels.bound(many)
        assertEquals(Hotels.MAX_HOTELS, cut.size)
        assertEquals(301L, cut.minOf { it.savedMs })
        assertEquals(cut.sortedBy { it.site }, cut)
        // the sites the reader knows stay first, whatever their time
        val kept = Hotels.bound(many + a.copy(savedMs = 0), keep = setOf("s1"))
        assertEquals(Hotels.MAX_HOTELS, kept.size)
        assertTrue(kept.any { it.site == "s1" })
        assertEquals(302L, kept.filter { it.site != "s1" }.minOf { it.savedMs })
        // a list within the limit is left as it is
        assertEquals(listOf(b, a), Hotels.bound(listOf(b, a)))
        assertEquals(listOf(a), Hotels.bound(listOf(b, a), keep = setOf("s1"), max = 1))
        // the phone's own storage reads no more either
        assertEquals(Hotels.MAX_HOTELS, Hotels.decode(many.joinToString("\n") { "${it.site},${it.savedMs},${it.place}" }).size)
    }

    @Test
    fun aFileFullOfHotelLinesGivesNoMoreThanTheLimit() {
        val text = buildString {
            append(head)
            for (i in 1..5_000) append("hotel=x").append(i).append(",9000000000000,p\n")
            append("hotel=s1,1900000000000,place:alpenhaus\n")
            append("day=2030-01-16,s1,7\n")
        }
        val m = SkiinFile.parseManifest(text)
        assertEquals(Hotels.MAX_HOTELS, m.hotels.size)
        // the hotel of the file's own day is among them, though the others claim a later time
        assertEquals(a, Hotels.of(m.hotels, "s1"))
        // and a file within the limit keeps a hotel of a site without a day in it
        val small = SkiinFile.parseManifest(head + "hotel=s2,1900000500000,place:chalet\nday=2030-01-16,s1,7\n")
        assertEquals(listOf(b), small.hotels)
    }
}
