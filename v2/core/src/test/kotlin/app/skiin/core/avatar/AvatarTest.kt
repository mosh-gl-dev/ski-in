package app.skiin.core.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AvatarTest {
    @Test fun theFirstFigureIsTheOneOfTheSpec() {
        // spec 05: man, adult, skin "בהיר", white helmet, amber lens, blue jacket, yellow gloves, black pants, red skis
        val d = Avatar.DEFAULT
        assertEquals(Avatar(Who.Man, Age.Adult, Skin.Light, Helmet.White, Lens.Amber, Jacket.Blue, Gloves.Yellow, Pants.Black, Skis.Red), d)
    }

    @Test fun theRowsHoldTheChoicesOfTheSpecInItsOrder() {
        assertEquals(2, Who.entries.size)
        assertEquals(3, Age.entries.size)
        assertEquals(6, Skin.entries.size)
        assertEquals(6, Helmet.entries.size)
        assertEquals(6, Lens.entries.size)
        assertEquals(Lens.Clear, Lens.entries.first())               // the clear lens first in its row
        assertEquals(8, Jacket.entries.size)
        assertEquals(6, Gloves.entries.size)
        assertEquals(6, Pants.entries.size)
        assertEquals(6, Skis.entries.size)
    }

    @Test fun codesAreUniqueInEveryRowAndFitTheServer() {
        val rows = listOf(Who.entries, Age.entries, Skin.entries, Helmet.entries, Lens.entries, Jacket.entries, Gloves.entries, Pants.entries, Skis.entries)
        for (row in rows) {
            val codes = row.map { (it as Choice).code }
            assertEquals(codes.size, codes.toSet().size)
            assertTrue(codes.all { it in 0..63 })
        }
    }

    @Test fun everyFigureGoesThroughCodesAndTextUnchanged() {
        val r = Random(7)
        var a = Avatar.DEFAULT
        repeat(200) {
            a = a.surprise(r).copy(who = Who.entries.random(r), age = Age.entries.random(r), skin = Skin.entries.random(r))
            assertEquals(Avatar.CODES, a.codes().size)
            assertEquals(a, Avatar.fromCodes(a.codes()))
            assertEquals(a, Avatar.decode(a.encode()))
        }
    }

    @Test fun theTextIsShort() {
        assertEquals(10, Avatar.DEFAULT.encode().length)
    }

    @Test fun theCodesComeInTheOrderOfTheSpecsRows() {
        val a = Avatar(Who.Woman, Age.Teen, Skin.Dark, Helmet.Pink, Lens.Clear, Jacket.Violet, Gloves.Green, Pants.Olive, Skis.White)
        assertEquals(
            listOf(Who.Woman, Age.Teen, Skin.Dark, Helmet.Pink, Lens.Clear, Jacket.Violet, Gloves.Green, Pants.Olive, Skis.White).map { it.code },
            a.codes(),
        )
        // the server reads the first one as "מי אני" (1 = woman, skiin/community.py)
        assertEquals(1, a.codes()[0])
    }

    @Test fun anUnknownValueBecomesTheDefaultOfItsRowOnly() {
        val codes = Avatar(jacket = Jacket.Red, skis = Skis.Violet).codes().toMutableList()
        codes[3] = 63                                               // no helmet has this code
        val a = Avatar.fromCodes(codes)!!
        assertEquals(Helmet.White, a.helmet)
        assertEquals(Jacket.Red, a.jacket)
        assertEquals(Skis.Violet, a.skis)
        assertEquals(Gloves.Yellow, Avatar.decode("1000000!")!!.gloves) // a character outside the alphabet
    }

    @Test fun shortAndLongListsAreRead() {
        assertEquals(Avatar.DEFAULT.copy(who = Who.Woman), Avatar.fromCodes(listOf(Who.Woman.code)))
        val longer = Avatar(pants = Pants.Olive).codes() + listOf(3, 4)   // rows of a later version
        assertEquals(Avatar(pants = Pants.Olive), Avatar.fromCodes(longer))
    }

    @Test fun noFigureIsNoFigure() {
        assertNull(Avatar.fromCodes(null))
        assertNull(Avatar.decode(null))
        assertNull(Avatar.decode(""))
        assertNull(Avatar.decode("2abcdefghi"))
    }

    @Test fun surpriseChangesGearOnlyAndAlwaysSomething() {
        val r = Random(1)
        val start = Avatar(who = Who.Woman, age = Age.Child, skin = Skin.Brown)
        var a = start
        repeat(500) {
            val b = a.surprise(r)
            assertNotEquals(a, b)
            assertEquals(start.who, b.who)
            assertEquals(start.age, b.age)
            assertEquals(start.skin, b.skin)
            a = b
        }
    }

    @Test fun aSeededFigureIsTheSameEveryTimeAndKeepsThePerson() {
        assertEquals(Avatar.seeded("a1b2c3"), Avatar.seeded("a1b2c3"))
        val s = Avatar.seeded("a1b2c3")
        assertEquals(Who.Man, s.who)
        assertEquals(Age.Adult, s.age)
        assertEquals(Skin.Light, s.skin)
        // different ids look different for most pairs
        val many = (0 until 50).map { Avatar.seeded("acct$it") }.toSet()
        assertTrue(many.size > 40)
    }

    @Test fun ageChangesProportionsAsTheSpecSays() {
        assertEquals(0.70f, Age.Child.body)
        assertEquals(1.20f, Age.Child.head)
        assertEquals(0.86f, Age.Teen.body)
        assertEquals(1.08f, Age.Teen.head)
    }

    @Test fun aClearLensShowsTheSkin() {
        val clear = Avatar(lens = Lens.Clear, skin = Skin.Dark)
        val seen = clear.lensSeen()
        // nearer the skin than the glass
        fun r(c: Int) = (c ushr 16) and 255
        assertTrue(kotlin.math.abs(r(seen) - r(Skin.Dark.argb)) < kotlin.math.abs(r(seen) - r(Lens.Clear.argb)))
        assertEquals(Lens.Amber.argb, Avatar().lensSeen())
    }

    @Test fun theMouthStaysReadableOnDarkSkin() {
        assertEquals(AvatarRules.MOUTH_ON_DARK, Avatar(skin = Skin.Dark).mouth())
        assertEquals(AvatarRules.MOUTH, Avatar(skin = Skin.Light).mouth())
    }

    @Test fun nameRules() {
        assertEquals("דנה", AvatarRules.cleanName("  דנה "))
        assertEquals("Yoav-2 K", AvatarRules.cleanName("Yoav-2 K"))
        assertNull(AvatarRules.cleanName("א"))
        assertNull(AvatarRules.cleanName("12345678901234567"))
        assertEquals("1234567890123456", AvatarRules.cleanName("1234567890123456"))
        assertNull(AvatarRules.cleanName("a\nb"))
        assertEquals("ג'ו", AvatarRules.cleanName("ג'ו"))          // the geresh of a Hebrew name
        assertNull(AvatarRules.cleanName("Dana!"))
        assertNull(AvatarRules.cleanName("dana!"))
        assertNull(AvatarRules.cleanName("   "))
    }
}
