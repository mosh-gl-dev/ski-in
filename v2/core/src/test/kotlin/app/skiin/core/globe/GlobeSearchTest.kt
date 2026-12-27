package app.skiin.core.globe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The globe's site search: accents, Hebrew, prefix before contains, the bigger site first. */
class GlobeSearchTest {
    private val sites = listOf(
        site("soelden", "Sölden", 46.97, 11.0, 144.0, "זלדן"),
        site("val", "Val d'Isère", 45.45, 6.98, 150.0, "ואל דיזר", "FR"),
        site("anton", "St. Anton am Arlberg", 47.13, 10.27, 305.0, "סנט אנטון"),
        site("lda", "Les Deux Alpes", 45.0, 6.12, 200.0, "לה דז אלפ", "FR"),
        site("ahuez", "Alpe d'Huez", 45.09, 6.07, 120.0, "אלפ דואז", "FR"),
        site("kuehtai", "Kühtai", 47.21, 11.02, 44.0),
        site("zell", "Zell am See", 47.32, 12.79, 77.0, "צל אם זה"),
        site("alta", "Alta Badia", 46.55, 11.88, 130.0, country = "IT"),
        site("cerm", "Cermis", 46.27, 11.48, 23.0, "צ'רמיס", "IT"),
    )

    private fun ids(q: String, limit: Int = GlobeRules.SEARCH_ROWS) = GlobeSearch.find(sites, q, limit).map { sites[it].id }

    @Test
    fun accentsAndCaseDoNotMatter() {
        assertEquals(listOf("soelden"), ids("solden"))
        assertEquals(listOf("soelden"), ids("SÖLDEN"))
        assertEquals(listOf("kuehtai"), ids("kuhtai"))
        assertEquals(listOf("val"), ids("val d isere"))
        assertEquals(listOf("anton"), ids("st anton"))
        assertEquals(listOf("anton"), ids("  St. Anton  "))
    }

    @Test
    fun namesThatStartWithTheQueryComeFirst() {
        // Alpe d'Huez and Alta Badia start with "al"; Les Deux Alpes and Val d'Isère hold it
        // (inside each kind the bigger site first: Alta Badia 130 before Alpe d'Huez 120, Les Deux Alpes 200 before Val d'Isère 150)
        assertEquals(listOf("alta", "ahuez", "lda", "val"), ids("al"))
        // Les Deux Alpes is bigger, but Alpe d'Huez starts with "alp"
        assertEquals(listOf("ahuez", "lda"), ids("alp"))
    }

    @Test
    fun hebrewNamesAreFound() {
        assertEquals(listOf("soelden"), ids("זלד"))
        assertEquals(listOf("anton"), ids("אנטון"))
        // niqqud typed in the query is folded away
        assertEquals(listOf("anton"), ids("סַנְט"))
        assertEquals(listOf("zell"), ids("צל אם"))
    }

    @Test
    fun gereshAndApostrophesAreIgnored() {
        // spec 07: "מתעלם... מגרש וגרשיים"
        assertEquals(listOf("cerm"), ids("צרמיס"))
        assertEquals(listOf("cerm"), ids("צ'רמיס"))
        assertEquals(listOf("cerm"), ids("צ׳רמיס"))
        assertEquals(listOf("val"), ids("val d'isere"))
        assertEquals(listOf("val"), ids("val disere"))
        assertEquals(listOf("ahuez"), ids("alpe d huez"))
        assertEquals(listOf("ahuez"), ids("alpe dhuez"))
    }

    @Test
    fun underTwoCharactersFindsNothing() {
        assertTrue(ids("").isEmpty())
        assertTrue(ids("a").isEmpty())
        assertTrue(ids("  a  ").isEmpty())
        assertTrue(ids("..").isEmpty())
        assertTrue(ids("zz").isEmpty())
    }

    @Test
    fun theLimitIsHonoured() {
        val many = List(20) { site("t$it", "Test $it", 46.0, 10.0, it.toDouble()) }
        val found = GlobeSearch.find(many, "test")
        assertEquals(GlobeRules.SEARCH_ROWS, found.size)
        assertEquals("the biggest first", 19, found[0])
        assertEquals(3, GlobeSearch.find(many, "test", 3).size)
        assertEquals(listOf(19, 18, 17), GlobeSearch.find(many, "test", 3))
        assertEquals(20, GlobeSearch.find(many, "test", 100).size)
    }
}
