package app.skiin.history

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Spec 06: the only speed in the product is the average of a whole continuous descent. No text of the app may
 * name a top speed, and the design's "הכי מהר" and "עד 61 קמ״ש" must not come back.
 */
class NoTopSpeedTest {
    private val strings = File("src/main/res/values/strings.xml").readText()

    @Test
    fun noTextNamesATopSpeed() {
        for (word in listOf("מהירות מרבית", "המהירות המרבית", "מהירות שיא", "הכי מהר", "מהירות רגעית")) {
            assertFalse("strings.xml says \"$word\"", strings.contains(word))
        }
        // "עד 61 קמ״ש": no text puts "עד" before a number of km/h
        assertFalse(Regex("""עד\s+%\d\$[ds]\s+קמ״ש""").containsMatchIn(strings))
    }

    @Test
    fun theRecordTagAndTheSpeedOfADescentAreWrittenAsTheSpecSays() {
        assertTrue(strings.contains("""<string name="tag_fastest">הירידה המהירה בחופשה</string>"""))
        assertTrue(strings.contains("""<string name="tl_avg">ממוצע %1${'$'}d קמ״ש</string>"""))
    }
}
