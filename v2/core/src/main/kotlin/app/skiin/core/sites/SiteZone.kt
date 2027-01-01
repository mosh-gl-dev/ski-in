package app.skiin.core.sites

import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The clock of a site: "a day" of a site is a calendar day in its time zone (spec 12; spec 03, "היום" by the site's
 * zone). The catalogue has countries, not zones. The server works it out from a table of standard offsets with the EU
 * and North American summer rules, the longitude deciding in countries with several zones (decision 71,
 * v2/server/skiin/sites.py `utc_offset_min`). This is the same table, so the phone and the server agree on which day
 * a moment belongs to; where a row of the table is one real zone it is given as that zone, so the summer change
 * comes from the zone rules of the phone (decision: SiteZone, not in the spec).
 *
 * Where the real zone keeps a summer time the server's table does not (the southern hemisphere, Israel, Lebanon,
 * Morocco's Ramadan hour, Iceland's lack of one), the real zone is used: the two differ by an hour at most and only
 * around midnight does that move a moment to another day; in the European and North American seasons, where the
 * sites are, they agree to the minute (SiteZoneTest).
 */
object SiteZone {
    /** The zone of a catalogue site: its main country and its centre's longitude. */
    fun of(site: Site): ZoneId = of(site.countries.firstOrNull().orEmpty(), site.lon)

    /** The zone of a site in [country] (ISO code, any case) at longitude [lon]. Never fails. */
    fun of(country: String, lon: Double): ZoneId {
        val cc = country.uppercase()
        EUROPE[cc]?.let { return zone(it, cc, lon) }
        FIXED[cc]?.let { return zone(it, cc, lon) }
        val base = baseMin(lon)
        if (cc == "US" || cc == "CA") NORTH_AMERICA[base]?.let { return zone(it, cc, lon) }
        return ZoneOffset.ofTotalSeconds(base * 60)
    }

    /**
     * The standard offset a longitude gives, minutes: whole hours, as the server's `int(round(lon / 15.0)) * 60`
     * (Python rounds a half to the even hour, as [Math.rint] does).
     */
    fun baseMin(lon: Double): Int {
        val l = if (lon.isFinite()) lon.coerceIn(-180.0, 180.0) else 0.0
        return Math.rint(l / 15.0).toInt() * 60
    }

    /** A zone id the phone does not know (an old zone database) falls back to the server's fixed offset. */
    private fun zone(id: String, cc: String, lon: Double): ZoneId = try {
        ZoneId.of(id)
    } catch (_: Exception) {
        ZoneOffset.ofTotalSeconds((FALLBACK_MIN[cc] ?: baseMin(lon)) * 60)
    }

    /**
     * The server's `_EU` (CET with EU summer time), `_EU2` (EET) and `_EU0` (WET) rows, each country by its own zone.
     * Kosovo has no zone of its own: Belgrade's.
     */
    private val EUROPE = mapOf(
        // _EU
        "AD" to "Europe/Andorra", "AT" to "Europe/Vienna", "BA" to "Europe/Sarajevo", "BE" to "Europe/Brussels",
        "CH" to "Europe/Zurich", "CZ" to "Europe/Prague", "DE" to "Europe/Berlin", "DK" to "Europe/Copenhagen",
        "ES" to "Europe/Madrid", "FR" to "Europe/Paris", "HR" to "Europe/Zagreb", "HU" to "Europe/Budapest",
        "IT" to "Europe/Rome", "LI" to "Europe/Vaduz", "LU" to "Europe/Luxembourg", "ME" to "Europe/Podgorica",
        "MK" to "Europe/Skopje", "NL" to "Europe/Amsterdam", "NO" to "Europe/Oslo", "PL" to "Europe/Warsaw",
        "RS" to "Europe/Belgrade", "SE" to "Europe/Stockholm", "SI" to "Europe/Ljubljana", "SK" to "Europe/Bratislava",
        "AL" to "Europe/Tirane", "XK" to "Europe/Belgrade", "MC" to "Europe/Monaco", "SM" to "Europe/San_Marino",
        // _EU2
        "BG" to "Europe/Sofia", "FI" to "Europe/Helsinki", "GR" to "Europe/Athens", "RO" to "Europe/Bucharest",
        "UA" to "Europe/Kiev", "LT" to "Europe/Vilnius", "LV" to "Europe/Riga", "EE" to "Europe/Tallinn",
        "CY" to "Asia/Nicosia",
        // _EU0
        "GB" to "Europe/London", "IE" to "Europe/Dublin", "PT" to "Europe/Lisbon", "IS" to "Atlantic/Reykjavik",
    )

    /**
     * The server's `_FIXED` row, by real zone. Kazakhstan stays a fixed +5: it moved to one zone in 2024 and a phone
     * with an older zone database would still say +6 for Almaty.
     */
    private val FIXED = mapOf(
        "JP" to "Asia/Tokyo", "KR" to "Asia/Seoul", "KP" to "Asia/Pyongyang", "CN" to "Asia/Shanghai",
        "TW" to "Asia/Taipei", "AU" to "Australia/Sydney", "NZ" to "Pacific/Auckland", "CL" to "America/Santiago",
        "AR" to "America/Argentina/Buenos_Aires", "GE" to "Asia/Tbilisi", "AM" to "Asia/Yerevan", "AZ" to "Asia/Baku",
        "TR" to "Europe/Istanbul", "IR" to "Asia/Tehran", "IL" to "Asia/Jerusalem", "LB" to "Asia/Beirut",
        "KZ" to "+05:00", "KG" to "Asia/Bishkek", "UZ" to "Asia/Tashkent", "IN" to "Asia/Kolkata",
        "PK" to "Asia/Karachi", "MA" to "Africa/Casablanca", "ZA" to "Africa/Johannesburg", "LS" to "Africa/Maseru",
        "BY" to "Europe/Minsk",
    )

    /** The standard offsets of the rows above, minutes, for a phone that knows none of the zone ids. */
    private val FALLBACK_MIN: Map<String, Int> = HashMap<String, Int>().apply {
        for (cc in listOf("BG", "FI", "GR", "RO", "UA", "LT", "LV", "EE", "CY")) put(cc, 120)
        for (cc in listOf("GB", "IE", "PT", "IS")) put(cc, 0)
        for (cc in EUROPE.keys) putIfAbsent(cc, 60)
        putAll(
            mapOf(
                "JP" to 540, "KR" to 540, "KP" to 540, "CN" to 480, "TW" to 480, "AU" to 600, "NZ" to 720, "CL" to -240,
                "AR" to -180, "GE" to 240, "AM" to 240, "AZ" to 240, "TR" to 180, "IR" to 210, "IL" to 120, "LB" to 120,
                "KZ" to 300, "KG" to 360, "UZ" to 300, "IN" to 330, "PK" to 300, "MA" to 60, "ZA" to 120, "LS" to 120,
                "BY" to 180,
            ),
        )
    }

    /**
     * The US and Canada by the standard offset of the longitude, each to a zone with the North American summer rule
     * (the server's `_NA`). Arizona and Hawaii keep no summer time; the server gives them one, and so does this
     * (Denver's and Adak's), which only matters in the summer.
     */
    private val NORTH_AMERICA = mapOf(
        -180 to "America/Miquelon", -240 to "America/Halifax", -300 to "America/New_York", -360 to "America/Chicago",
        -420 to "America/Denver", -480 to "America/Los_Angeles", -540 to "America/Anchorage", -600 to "America/Adak",
    )
}
