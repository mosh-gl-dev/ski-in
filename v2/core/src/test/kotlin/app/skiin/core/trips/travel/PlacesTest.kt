package app.skiin.core.trips.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

class PlacesTest {
    /** Writes [p] in the format of places.bin (Places.kt and v2/tools/build_places.py describe it). */
    private fun write(p: Places): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { d ->
            fun text(s: String) {
                val b = s.toByteArray(Charsets.UTF_8)
                d.writeByte(b.size)
                d.write(b)
            }
            d.write("SKPL".toByteArray(Charsets.US_ASCII))
            d.writeByte(1)
            d.writeInt(p.airports.size)
            d.writeInt(p.cities.size)
            for (a in p.airports) {
                d.write(a.iata.toByteArray(Charsets.US_ASCII))
                d.writeInt(Math.round(a.lat * 1e5).toInt())
                d.writeInt(Math.round(a.lon * 1e5).toInt())
                d.write(a.country.toByteArray(Charsets.US_ASCII))
                d.writeByte(if (a.large) 1 else 0)
                text(a.name)
                text(a.city)
                text(a.cityHe)
            }
            for (c in p.cities) {
                d.writeInt(Math.round(c.lat * 1e5).toInt())
                d.writeInt(Math.round(c.lon * 1e5).toInt())
                d.writeInt(c.population.toInt())
                d.write(c.country.toByteArray(Charsets.US_ASCII))
                text(c.name)
                text(c.he)
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun theFileIsReadBackAsItWasWritten() {
        val big = City("Big", "", "ZZ", 1.0, 2.0, 3_000_000_000L)
        val back = Places.read(write(Places(Trav.places.airports, Trav.places.cities + big)))
        assertEquals(Trav.places.airports.size, back.airports.size)
        val tlv = back.airport("tlv")!!
        assertEquals("Ben Gurion International Airport", tlv.name)
        assertEquals("תל אביב", tlv.cityHe)
        assertEquals("Tel Aviv", tlv.city)
        assertEquals("IL", tlv.country)
        assertEquals(32.0114, tlv.lat, 1e-6)
        assertEquals(34.8867, tlv.lon, 1e-6)
        assertTrue(tlv.large)
        assertEquals(false, back.airport("INN")!!.large)
        val ibk = back.cities.first { it.name == "Innsbruck" }
        assertEquals("אינסברוק", ibk.he)
        assertEquals(132_493L, ibk.population)
        // a population above 2^31 is read as unsigned
        assertEquals(3_000_000_000L, back.cities.last().population)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aFileOfAnotherKindIsRefused() {
        Places.read("SKSC\u0001".toByteArray(Charsets.US_ASCII) + ByteArray(8))
    }

    @Test
    fun cityNamesFallBackToLatin() {
        val c = City("Bergamo", "", "IT", 45.7, 9.67, 121_200)
        assertEquals("Bergamo", c.name(true))
        assertEquals("תל אביב", Trav.tlv.cityName(true))
        assertEquals("Tel Aviv", Trav.tlv.cityName(false))
        assertEquals("Nadi", Trav.nan.cityName(true))
        assertEquals("X Airport", Airport("XXX", "X Airport", "", "", "ZZ", 0.0, 0.0, false).cityName(true))
    }

    /** The asset the app ships, when it is there (v2/tools/build_places.py writes it). */
    @Test
    fun theAssetHoldsTheAirportsAndCitiesOfAHoliday() {
        val f = listOf(File("../app/src/main/assets/places/places.bin"), File("v2/app/src/main/assets/places/places.bin")).firstOrNull { it.isFile }
        assumeTrue("places.bin not built", f != null)
        assertTrue(f!!.length() < 1_500_000)
        val p = Places.read(f.readBytes())
        assertTrue(p.airports.size > 2_000)
        assertTrue(p.cities.size > 4_000)
        assertTrue(p.cities.all { it.population >= 100_000 })
        val tlv = p.airport("TLV")!!
        assertEquals("תל אביב", tlv.cityHe)
        val inn = p.airport("INN")!!
        assertEquals("אינסברוק", inn.cityHe)
        assertSame(tlv, p.airportNear(32.0, 34.88))
        assertSame(inn, p.airportNear(47.26, 11.35))
        val ibk = p.cityNear(47.265, 11.40)
        assertNotNull(ibk)
        assertEquals("Innsbruck", ibk!!.name)
        assertEquals("אינסברוק", ibk.he)
    }
}
