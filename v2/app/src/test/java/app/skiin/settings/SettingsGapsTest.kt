package app.skiin.settings

import app.skiin.R
import app.skiin.nav.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The settings gaps of spec 11: the range of "דגימה מלאה" as a promise, and the strings added for them. */
class SettingsGapsTest {
    private fun s(id: Int, vararg args: Any) = TestStrings.text(id, args)

    @Test
    fun theRangeOfFullSamplingIsAPromiseInBothSystems() {
        // spec 10, rule 15: a promise given in km shows "62 מייל (100 ק״מ)" in imperial
        assertTrue(s(R.string.set_full_sub_u, "100 ק״מ").startsWith("כבוי כברירת מחדל: רחוק יותר מ-100 ק״מ מאתר סקי"))
        assertTrue(s(R.string.set_full_sub_u, "62 מייל (100 ק״מ)").contains("רחוק יותר מ-62 מייל (100 ק״מ) מאתר סקי"))
        assertTrue(s(R.string.set_full_ask_u, "62 מייל (100 ק״מ)").contains("את כלל הטווח של 62 מייל (100 ק״מ):"))
    }

    @Test
    fun theTextsThatTakeTheRangeNameNoUnitThemselves() {
        for (id in listOf(R.string.set_full_sub_u, R.string.set_full_ask_u)) {
            val text = s(id, "X")
            for (unit in listOf("ק״מ", "מייל")) assertFalse(text.contains(unit))
        }
    }

    @Test
    fun theSettingsScreenNoLongerWritesKmByItself() {
        val code = File("src/main/java/app/skiin/settings/SettingsScreen.kt").readText()
        assertFalse(code.contains("R.string.set_full_sub,"))
        assertFalse(code.contains("R.string.set_full_ask,"))
        assertTrue(code.contains("promiseKm(Rules.RECORDING_RANGE_KM)"))
    }

    @Test
    fun theNewStringsAreInNoOtherFile() {
        val dir = File("src/main/res/values")
        val name = Regex("<string name=\"([^\"]+)\"")
        val mine = name.findAll(File(dir, "strings_w5_settings.xml").readText()).map { it.groupValues[1] }.toList()
        assertEquals(mine.size, mine.toSet().size)
        val others = dir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") && f.name != "strings_w5_settings.xml" }!!
            .flatMap { f -> name.findAll(f.readText()).map { it.groupValues[1] }.toList() }.toSet()
        for (n in mine) assertFalse(n, n in others)
    }

    @Test
    fun thePartnersLineOfTheDeletionIsTheSpecsSentence() {
        assertEquals("אתה שותף רשום. המחיקה מוותרת על הנקודות שלך; מסמכי ההסכם נשמרים כנדרש בחוק", s(R.string.del_partner))
    }
}
