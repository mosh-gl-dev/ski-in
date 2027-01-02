package app.skiin.packs

import app.skiin.R
import app.skiin.core.packs.PackLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The phone side of the detail levels that needs no phone. */
class PackLevelAppTest {
    @Test
    fun eachLevelHasItsOwnName() {
        assertEquals(R.string.pack_level_light, levelName(PackLevel.Light))
        assertEquals(R.string.pack_level_full, levelName(PackLevel.Full))
    }

    @Test
    fun theDownloadQuestionNamesNoLevelUnlessGivenOne() {
        // a country the server has one size of: the question stays as it was
        assertNull(AskStep.Ask("AT", 3, 10L).level)
        assertEquals(PackLevel.Light, AskStep.Ask("AT", 3, 10L, PackLevel.Light).level)
    }

    @Test
    fun aRowWithoutLevelsOffersNoMove() {
        val plain = PackRowView("AT", "אוסטריה", 3, 10L, "1.1.2027", 0L, false, null)
        assertNull(plain.level)
        assertEquals(0L, plain.upBytes)
        val menu = LevelMenuView("אוסטריה", PackLevel.Light, 6_000_000L, offline = true)
        assertEquals(PackLevel.Light, menu.level)
    }
}
