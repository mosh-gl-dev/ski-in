package app.skiin.core.transfer

import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.Helmet
import app.skiin.core.avatar.Jacket
import app.skiin.core.avatar.Lens
import app.skiin.core.avatar.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Synthetic recordings only: made-up times and a made-up place. */
class TransferTest {
    private val d16 = LocalDate.of(2030, 1, 16)
    private val d17 = LocalDate.of(2030, 1, 17)

    private fun p(t: Long, id: String = "a1b2c3") = "P,$id,$t,${t * 1_000_000},45.1000000,7.2000000,2000,,5,3,4,,90,gps,800,77,0"
    private fun b(t: Long) = "B,a1b2c3,$t,${t * 1_000_000},801.5"

    /** A day of [n] points a second apart from [t0], with a header and an event. */
    private fun day(t0: Long, n: Int): List<String> =
        listOf("H,1,a1b2c3,Dana,$t0,2.0.0") + (0 until n).map { p(t0 + it * 1000L) } + "E,a1b2c3,${t0 + n * 1000L},STOP,by hand"

    @Test
    fun scrubTakesTheIdAndTheNicknameAndNothingElse() {
        assertEquals("P,,5,5000000,45.1000000,7.2000000,2000,,5,3,4,,90,gps,800,77,0", RecLines.scrub(p(5)))
        assertEquals("P,,5,1", RecLines.scrub("P,\"x,\"\"y\",5,1"))
        assertEquals("B,,9,9000000,801.5", RecLines.scrub(b(9)))
        assertEquals("E,,7,STOP,\"a,b\"", RecLines.scrub("E,dev,7,STOP,\"a,b\""))
        assertEquals("H,1,,,100,2.0.0", RecLines.scrub("H,1,dev,Dana,100,2.0.0"))
        assertEquals("H,1,,", RecLines.scrub("H,1,dev,Dana"))
        assertEquals("not a record", RecLines.scrub("not a record"))
    }

    @Test
    fun timeOfARecord() {
        assertEquals(5L, RecLines.time(p(5)))
        assertEquals(5L, RecLines.time(RecLines.scrub(p(5))))
        assertEquals(7L, RecLines.time("E,\"a,b\",7,X,"))
        assertNull(RecLines.time("H,1,dev,,5,2"))
        assertNull(RecLines.time("P,dev"))
    }

    @Test
    fun recordingTimeSkipsGaps() {
        // 10 points a second apart (9 s), a gap of 5 minutes, 4 pressure records 5 s apart (15 s)
        val lines = (0 until 10).map { p(it * 1000L) } + (0 until 4).map { b(309_000L + it * 5000L) }
        assertEquals(24_000L, RecLines.recordedMs(lines.asSequence()))
        assertEquals(0L, RecLines.recordedMs(sequenceOf("H,1,x,,0,1", "E,x,5,A,")))
    }

    @Test
    fun theFileComesBackAsItWent() {
        val days = mapOf(d16 to day(1_000_000L, 120), d17 to day(90_000_000L, 30))
        val m = Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 1, listOf(ExportDay(d17, "s2", 29_000), ExportDay(d16, "s1", 119_000)))
        val out = ByteArrayOutputStream()
        val seen = ArrayList<Int>()
        SkiinFile.write(out, m, { days[it]?.asSequence() }, progress = { seen.add(it) })
        assertEquals(listOf(1, 2), seen)

        val back = SkiinFile.readManifest(ByteArrayInputStream(out.toByteArray()))
        assertEquals(listOf(d16, d17), back.days.map { it.date })
        assertEquals(d16, back.first)
        assertEquals(d17, back.last)
        assertEquals("s1", back.days[0].site)

        val read = LinkedHashMap<LocalDate, List<String>>()
        SkiinFile.read(ByteArrayInputStream(out.toByteArray()), { d, lines -> read[d.date] = lines.toList() })
        assertEquals(listOf(d16, d17), read.keys.toList())
        assertEquals(days[d16]!!.map(RecLines::scrub), read[d16])
        // nothing of the install or the person is left in the file
        val text = String(out.toByteArray(), Charsets.ISO_8859_1) + read.values.flatten().joinToString()
        assertFalse(read.values.flatten().any { "a1b2c3" in it || "Dana" in it })
        assertTrue(text.isNotEmpty())
        assertEquals("SkiIn-2030-01-20.skiin", SkiinFile.fileName(m.created))
    }

    @Test
    fun aFileThatIsNoExportIsUnreadable() {
        expect(TransferError.Kind.Unreadable) { SkiinFile.readManifest(ByteArrayInputStream("\u0089PNG not a zip".toByteArray())) }
        expect(TransferError.Kind.Unreadable) { SkiinFile.readManifest(ByteArrayInputStream(ByteArray(0))) }
        expect(TransferError.Kind.Unreadable) { SkiinFile.readManifest(ByteArrayInputStream(zipOf("days/2030-01-16.csv" to "P,x,1"))) }
        expect(TransferError.Kind.Unreadable) { SkiinFile.readManifest(ByteArrayInputStream(zipOf(SkiinFile.MANIFEST to "format=other\nversion=1\ncreated=2030-01-01"))) }
        expect(TransferError.Kind.Unreadable) { SkiinFile.parseManifest("format=skiin-export\nversion=1\ncreated=2030-01-01\nday=2030-01-16,s,1\nday=2030-01-16,s,2") }
        expect(TransferError.Kind.Unreadable) { SkiinFile.parseManifest("format=skiin-export\nversion=1\ncreated=2030-01-01\nday=yesterday,s,1") }
    }

    @Test
    fun aFileOfANewerVersionSaysSo() {
        expect(TransferError.Kind.Newer) { SkiinFile.parseManifest("format=skiin-export\nversion=${TransferRules.FORMAT_VERSION + 1}\ncreated=2030-01-01") }
    }

    @Test
    fun unknownKeysAndStrayEntriesAreSkipped() {
        val m = SkiinFile.parseManifest("format=skiin-export\nversion=1\ncreated=2030-01-01\nhotel=1,2,3\nday=2030-01-16,s,5\n")
        assertEquals(1, m.days.size)
        val zip = zipOf(SkiinFile.MANIFEST to SkiinFile.manifestText(m), "days/2030-01-15.csv" to p(1), "notes.txt" to "x", "days/2030-01-16.csv" to p(2))
        val read = ArrayList<LocalDate>()
        SkiinFile.read(ByteArrayInputStream(zip), { d, lines -> lines.toList(); read.add(d.date) })
        assertEquals(listOf(d16), read)
    }

    // ---- the figure in the file (spec 05: "הדמות נכללת בגיבוי, בייצוא ובייבוא"; spec 11: "בנוסף 9 ערכי הדמות")

    @Test
    fun theFigureGoesIntoTheFileAndComesBack() {
        val figure = Avatar(who = Who.Woman, helmet = Helmet.Red, lens = Lens.Clear, jacket = Jacket.Violet)
        val m = Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 1, listOf(ExportDay(d16, "s1", 119_000)), figure, 1_900_000_000_000L)
        val out = ByteArrayOutputStream()
        SkiinFile.write(out, m, { day(1_000_000L, 5).asSequence() })

        val head = SkiinFile.readManifest(ByteArrayInputStream(out.toByteArray()))
        assertEquals(figure, head.avatar)
        assertEquals(1_900_000_000_000L, head.avatarMs)
        // the walk over the days gives the same table of contents, and the days are as before
        val read = ArrayList<LocalDate>()
        val walked = SkiinFile.read(ByteArrayInputStream(out.toByteArray()), { d, lines -> lines.toList(); read.add(d.date) })
        assertEquals(figure, walked.avatar)
        assertEquals(listOf(d16), read)
    }

    /** The format itself, line by line: what another version of the app will have to read. */
    @Test
    fun theFormatOfTheFigureLines() {
        val m = Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 3, listOf(ExportDay(d16, "s1", 7)), Avatar.DEFAULT, 42L)
        assertEquals(
            "format=skiin-export\nversion=1\ncreated=2030-01-20\napp=2.0.0\nrules=3\n" +
                "avatar=${Avatar.DEFAULT.encode()}\navatar_t=42\nday=2030-01-16,s1,7\n",
            SkiinFile.manifestText(m),
        )
        // "1" and the nine codes of the rows, in the order of the spec: who, age, skin, helmet, lens, jacket, gloves, pants, skis
        assertEquals("1001000400", Avatar.DEFAULT.encode())
        // the figure did not change the version: an app from before it still reads the file (it skips the two lines)
        assertEquals(1, TransferRules.FORMAT_VERSION)
        // nothing of the person: no name line, whatever is saved on the phone
        assertFalse(SkiinFile.manifestText(m).contains("name"))
    }

    @Test
    fun aFileWithoutAFigureHasNoFigureLines() {
        val m = Manifest(1, LocalDate.of(2030, 1, 20), "2.0.0", 1, listOf(ExportDay(d16, "s1", 7)))
        assertFalse(SkiinFile.manifestText(m).contains("avatar"))
        val back = SkiinFile.parseManifest(SkiinFile.manifestText(m))
        assertNull(back.avatar)
        assertEquals(0L, back.avatarMs)
    }

    @Test
    fun anOldFileWithoutTheFigureStillReads() {
        // exactly what the app wrote before the figure was part of the file
        val old = "format=skiin-export\nversion=1\ncreated=2026-12-25\napp=2.0.0\nrules=1\nday=2030-01-16,s1,119000\n"
        val m = SkiinFile.parseManifest(old)
        assertNull(m.avatar)
        assertEquals(0L, m.avatarMs)
        assertEquals(listOf(d16), m.days.map { it.date })
        assertEquals(old, SkiinFile.manifestText(m))
    }

    @Test
    fun aFigureThisAppCannotReadIsNoFigureAndNeverABrokenFile() {
        val head = "format=skiin-export\nversion=1\ncreated=2030-01-01\n"
        // a figure text of another version, an empty one, and a time that is no number
        assertNull(SkiinFile.parseManifest(head + "avatar=9zzzzzzzzz\navatar_t=5\nday=2030-01-16,s,5\n").avatar)
        assertEquals(0L, SkiinFile.parseManifest(head + "avatar=9zzzzzzzzz\navatar_t=5\n").avatarMs)
        assertNull(SkiinFile.parseManifest(head + "avatar=\navatar_t=5\n").avatar)
        val noTime = SkiinFile.parseManifest(head + "avatar=${Avatar.DEFAULT.encode()}\navatar_t=soon\n")
        assertEquals(Avatar.DEFAULT, noTime.avatar)
        assertEquals(0L, noTime.avatarMs)
        assertEquals(0L, SkiinFile.parseManifest(head + "avatar=${Avatar.DEFAULT.encode()}\navatar_t=-7\n").avatarMs)
        // a value of a row this app does not know becomes the row's default, and a tenth value (a row added later) is ignored
        val later = SkiinFile.parseManifest(head + "avatar=1zz1300400Q\n").avatar
        assertEquals(Avatar.DEFAULT.copy(helmet = Helmet.Blue), later)
    }

    @Test
    fun aCutFileKeepsTheDaysBeforeTheCut() {
        val days = mapOf(d16 to day(1_000_000L, 2000), d17 to day(90_000_000L, 2000))
        val m = Manifest(1, d17, "2", 1, listOf(ExportDay(d16, "s", 1), ExportDay(d17, "s", 1)))
        val out = ByteArrayOutputStream()
        SkiinFile.write(out, m, { days[it]?.asSequence() })
        val whole = out.toByteArray()
        val cut = whole.copyOf(whole.size * 3 / 4)
        val done = ArrayList<LocalDate>()
        try {
            SkiinFile.read(ByteArrayInputStream(cut), { d, lines -> lines.toList(); done.add(d.date) })
        } catch (_: java.io.IOException) {
            // the cut fell inside a day: that day was not finished
        }
        assertEquals(listOf(d16), done)
    }

    @Test
    fun mergeByRule4() {
        val local = ExportDay(d16, "s", 3_600_000)
        assertEquals(Merge.Add, DayMerge.decide(null, local))
        assertEquals(Merge.Keep, DayMerge.decide(local, local.copy(recordedMs = 3_659_999)))
        assertEquals(Merge.Replace, DayMerge.decide(local, local.copy(recordedMs = 3_660_000)))
        assertEquals(Merge.Keep, DayMerge.decide(local, local.copy(recordedMs = 1_000)))
        // another site on the same date is not the same day, and a file holds one: the phone's copy stays
        assertEquals(Merge.Keep, DayMerge.decide(local, local.copy(site = "t", recordedMs = 9_000_000)))
        assertEquals(Merge.Replace, DayMerge.decide(local.copy(site = ""), local.copy(recordedMs = 9_000_000)))
        val c = MergeCount() + Merge.Add + Merge.Add + Merge.Replace + Merge.Keep
        assertEquals(MergeCount(2, 1, 1), c)
        assertTrue(c.changed)
        assertFalse(MergeCount(kept = 14).changed)
    }

    @Test
    fun syncPlan() {
        val d15 = LocalDate.of(2030, 1, 15)
        val d18 = LocalDate.of(2030, 1, 18)
        val phone = listOf(ExportDay(d15, "s", 1000), ExportDay(d16, "s", 600_000), ExportDay(d17, "s", 600_000), ExportDay(d18, "s", 60_000))
        val stamps = mapOf(d15 to "a", d16 to "b2", d17 to "c", d18 to "d")
        val sent = mapOf(d16 to "b1", d17 to "c")
        val server = listOf(
            ExportDay(d16, "s", 600_000),                       // sent from here, changed since: up again
            ExportDay(d17, "s", 600_000),                       // sent from here, unchanged: nothing
            ExportDay(d18, "s", 7_200_000),                     // longer by far in the backup: comes down
            ExportDay(LocalDate.of(2030, 1, 19), "s", 5_000),   // not on the phone: comes down
            ExportDay(LocalDate.of(2030, 1, 14), "s", 5_000),   // deleted here: leaves the backup
        )
        val plan = SyncPlan.of(phone, { stamps.getValue(it) }, sent, server, setOf(LocalDate.of(2030, 1, 14)))
        assertEquals(listOf(d15, d16), plan.upload)
        assertEquals(listOf(d18 to Merge.Replace, LocalDate.of(2030, 1, 19) to Merge.Add), plan.download.map { it.first.date to it.second })
        assertEquals(listOf(LocalDate.of(2030, 1, 14)), plan.remove)
        assertEquals(2, plan.same)
    }

    @Test
    fun aDayBackedUpByAnotherPhoneIsReplacedOnlyByALongerOne() {
        val server = listOf(ExportDay(d16, "s", 600_000))
        val shorter = SyncPlan.of(listOf(ExportDay(d16, "s", 620_000)), { "x" }, emptyMap(), server, emptySet())
        assertEquals(emptyList<LocalDate>(), shorter.upload)
        val longer = SyncPlan.of(listOf(ExportDay(d16, "s", 700_000)), { "x" }, emptyMap(), server, emptySet())
        assertEquals(listOf(d16), longer.upload)
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun expect(kind: TransferError.Kind, block: () -> Unit) {
        try {
            block()
            fail("no TransferError")
        } catch (e: TransferError) {
            assertEquals(kind, e.kind)
        }
    }
}
