package app.skiin.core.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Resuming a cut file (v2/server/README.md, "Resume"), the meta line, and what a press of "הורד" leads to. */
class PackResumeTest {
    @Test
    fun aFreshFileAsksForTheGzipBytesOnly() {
        assertEquals(mapOf("Accept-Encoding" to "gzip"), PackResume.headers(0, "", null))
    }

    @Test
    fun aKeptPartAsksForTheRestOfTheSameFile() {
        val h = PackResume.headers(4096, "5febffc3f900", have = "aaaaaaaaaaaa")
        assertEquals("bytes=4096-", h["Range"])
        assertEquals("\"5febffc3f900\"", h["If-Range"])
        // a resume never also asks "is mine current": the two would contradict
        assertFalse(h.containsKey("If-None-Match"))
    }

    @Test
    fun aFileOnThePhoneIsAskedAboutByItsEtag() {
        assertEquals("\"aaaaaaaaaaaa\"", PackResume.headers(0, "", "aaaaaaaaaaaa")["If-None-Match"])
    }

    @Test
    fun theAnswerDecidesWhatHappensToTheKeptPart() {
        assertEquals(PackResume.Step.Append, PackResume.step(206, "bytes 4096-9999/10000", 4096))
        // a range that does not start where the kept part ends would mix two files
        assertEquals(PackResume.Step.Fail, PackResume.step(206, "bytes 0-9999/10000", 4096))
        assertEquals(PackResume.Step.Restart, PackResume.step(200, null, 4096))
        assertEquals(PackResume.Step.Same, PackResume.step(304, null, 0))
        assertEquals(PackResume.Step.Complete, PackResume.step(416, "bytes */10000", 10000))
        assertEquals(PackResume.Step.Fail, PackResume.step(416, "bytes */10000", 12000))
        assertEquals(PackResume.Step.Fail, PackResume.step(503, null, 0))
    }

    @Test
    fun contentRangeIsRead() {
        assertEquals(10000L, PackResume.total("bytes 4096-9999/10000"))
        assertEquals(4096L, PackResume.start("bytes 4096-9999/10000"))
        assertEquals(-1L, PackResume.total(null))
        assertEquals(-1L, PackResume.start("nonsense"))
    }

    @Test
    fun theMetaLineGoesRoundAndABrokenOneIsNone() {
        val m = PackMeta("5febffc3f900", "0123456789ab", 3, 123456)
        val back = PackMeta.parse(m.line())!!
        assertEquals("5febffc3f900", back.docEtag)
        assertEquals("0123456789ab", back.heightsEtag)
        assertEquals(3, back.mapVersion)
        assertEquals(123456L, back.bytes)
        assertNull(PackMeta.parse("only three parts"))
        assertNull(PackMeta.parse(null))
        assertEquals("5febffc3f900", PackMeta.bare("W/\"5febffc3f900\""))
        assertEquals("", PackMeta.bare(null))
    }

    @Test
    fun aPressOfDownloadChecksReceptionThenRoomThenMobileData() {
        val mb = PackRules.MB
        assertEquals(PackGate.Offline, PackPlan.gate(PackNet.None, 10 * mb, 1_000 * mb))
        // 1.5 times the download must be free
        assertEquals(PackGate.NoSpace, PackPlan.gate(PackNet.Wifi, 10 * mb, 14 * mb))
        assertEquals(PackGate.Go, PackPlan.gate(PackNet.Wifi, 10 * mb, 15 * mb))
        assertEquals(PackGate.Cellular, PackPlan.gate(PackNet.Cellular, 10 * mb, 15 * mb))
        assertEquals(1L, PackPlan.shortMb(10 * mb, 14 * mb))
    }
}
