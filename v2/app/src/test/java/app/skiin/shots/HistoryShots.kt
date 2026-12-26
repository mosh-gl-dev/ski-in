package app.skiin.shots

import androidx.compose.runtime.Composable
import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import app.skiin.core.trips.DayLeg
import app.skiin.core.trips.LegType
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.StatsRange
import app.skiin.core.trips.Sum
import app.skiin.core.trips.Trips
import app.skiin.data.Synth
import app.skiin.history.DayLineActions
import app.skiin.history.DayLineScreen
import app.skiin.history.DayLineView
import app.skiin.history.DayPhase
import app.skiin.history.HistoryActions
import app.skiin.history.HistoryScreen
import app.skiin.history.HistoryView
import app.skiin.history.ImportScreen
import app.skiin.history.ImportState
import app.skiin.history.Loading
import app.skiin.history.TripActions
import app.skiin.history.TripScreen
import app.skiin.history.TripView
import app.skiin.stats.StatsActions
import app.skiin.stats.StatsScreen
import app.skiin.stats.StatsView
import app.skiin.ui.Tab
import app.skiin.ui.TabBar
import java.time.LocalDate
import java.time.ZoneId

/**
 * The pictures of "הגלישות שלי". Two sets of days are drawn: the made-up three-day recording after it went
 * through the whole pipeline ([Synth], names ending in -synth), and days written by hand to hold what the
 * designs hold (three holidays, a lunch, a record descent, estimated and unknown stretches), for looking at
 * beside History.png, Trip.png, Day.png and Stats.png.
 */
object HistoryShots {
    private val zone = ZoneId.of("Europe/Vienna")
    private val ischgl = SiteRef("isc", "אישגל", "Ischgl", "אוסטריה", 46.97, 10.29, zone.id, 8.0)
    private val stAnton = SiteRef("sta", "סנט אנטון", "St. Anton", "אוסטריה", 47.13, 10.27, zone.id, 8.0)
    private val valThorens = SiteRef("vt", "ואל טורנס", "Val Thorens", "צרפת", 45.30, 6.58, "Europe/Paris", 8.0)

    private fun at(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun sum(legs: List<DayLeg>): Sum {
        val down = legs.filter { it.type == LegType.DESCENT }
        val up = legs.filter { it.type == LegType.LIFT }
        fun of(g: Grade) = down.filter { it.grade == g }.sumOf { it.lengthM }
        return Sum(
            if (down.isEmpty()) 0 else 1, down.size, up.size, down.sumOf { it.lengthM }, down.sumOf { it.verticalM }, up.sumOf { it.lengthM },
            legs.sumOf { it.estimatedM }, down.sumOf { it.movingMs }, of(Grade.BLUE), of(Grade.RED), of(Grade.BLACK),
        )
    }

    private fun day(date: LocalDate, site: SiteRef, legs: List<DayLeg>) = SkiDay(date, site, sum(legs), legs, legs.lastOrNull()?.endMs ?: 0L)

    /** A plain day: [runs] times a lift and a descent, with a lunch in the middle. */
    private fun plain(date: LocalDate, site: SiteRef, runs: Int, km: Double, drop: Double, kmh: Int = 52): SkiDay {
        val legs = ArrayList<DayLeg>()
        var t = at(date, 8, 55)
        val grades = listOf(Grade.BLUE, Grade.RED, Grade.RED, Grade.BLUE, Grade.BLACK, Grade.BLUE, Grade.RED)
        for (i in 0 until runs) {
            if (i == runs / 2) {
                legs.add(DayLeg(LegType.REST, t, t + 50 * 60_000L, name = "Idalp"))
                t += 50 * 60_000L
            }
            legs.add(DayLeg(LegType.LIFT, t, t + 11 * 60_000L, sign = "A${i % 4 + 1}", name = "Bahn ${i % 4 + 1}", lengthM = 2600.0, verticalM = drop / runs))
            t += 13 * 60_000L
            legs.add(
                DayLeg(
                    LegType.DESCENT, t, t + 12 * 60_000L, sign = "${i % 9 + 1}", grade = grades[i % grades.size], lengthM = km * 1000 / runs,
                    verticalM = drop / runs, movingMs = 9 * 60_000L, avgKmh = kmh - (i * 7) % 15,
                ),
            )
            t += 15 * 60_000L
        }
        return day(date, site, legs)
    }

    private fun lift(d: LocalDate, h: Int, m: Int, name: String, up: Int, sign: String? = null, est: Estimated = Estimated.NONE) =
        DayLeg(LegType.LIFT, at(d, h, m), at(d, h, m) + 10 * 60_000L, sign = sign, name = name, lengthM = 2700.0, verticalM = up.toDouble(), estimated = est, estimatedM = if (est == Estimated.NONE) 0.0 else 900.0)

    private fun run(
        d: LocalDate, h: Int, m: Int, sign: String?, grade: Grade?, km: Double, drop: Int, kmh: Int?, to: String? = null,
        est: Estimated = Estimated.NONE, unknown: Boolean = false,
    ) = DayLeg(
        LegType.DESCENT, at(d, h, m), at(d, h, m) + 10 * 60_000L, sign = sign, name = to, grade = grade, lengthM = km * 1000, verticalM = drop.toDouble(),
        movingMs = 8 * 60_000L, avgKmh = kmh, estimated = est, estimatedM = if (est == Estimated.NONE) 0.0 else km * 400, routeUnknown = unknown,
        unknownVerticalM = if (unknown) drop.toDouble() else 0.0,
    )

    /** The second day of the design, 16 December: 15 descents, a lunch at Idalp, the fastest descent on run 14a, a coffee. */
    private fun designDay(d: LocalDate): SkiDay {
        val legs = ArrayList<DayLeg>()
        legs += lift(d, 8, 50, "Silvrettabahn", 940, "A1")
        legs += lift(d, 9, 4, "Idjochbahn", 440, "B2")
        legs += run(d, 9, 16, "2", Grade.RED, 2.6, 440, 61, "Idalp")
        legs += lift(d, 9, 27, "Flimjochbahn", 430, "B3")
        legs += run(d, 9, 40, "7", Grade.BLUE, 3.1, 430, 54, "Idalp")
        for (i in 0 until 6) {
            legs += lift(d, 9 + (52 + i * 24) / 60, (52 + i * 24) % 60, "Idjochbahn", 440, "B2")
            legs += run(d, 9 + (64 + i * 24) / 60, (64 + i * 24) % 60, "${3 + i}", if (i % 2 == 0) Grade.BLUE else Grade.RED, 2.7, 440, 50 + i)
        }
        legs += DayLeg(LegType.REST, at(d, 12, 20), at(d, 13, 5), name = "Idalp")
        legs += lift(d, 13, 5, "Idjochbahn", 440, "B2")
        legs += run(d, 13, 18, "14a", Grade.BLACK, 2.2, 440, 78)
        for (i in 0 until 5) {
            legs += lift(d, 13 + (30 + i * 20) / 60, (30 + i * 20) % 60, "Flimjochbahn", 430, "B3")
            legs += run(d, 13 + (41 + i * 20) / 60, (41 + i * 20) % 60, "${20 + i}", if (i % 2 == 0) Grade.RED else Grade.BLUE, 2.5, 430, 48 + i)
        }
        legs += DayLeg(LegType.REST, at(d, 15, 10), at(d, 15, 25))
        legs += lift(d, 15, 25, "Flimjochbahn", 430, "B3")
        legs += run(d, 15, 38, "1", Grade.RED, 7.2, 1370, 66, "הכפר").copy(endMs = at(d, 16, 10))
        return day(d, ischgl, legs)
    }

    /** A day with everything that can go wrong in it: an estimated lift, a partly estimated descent, a descent whose way is unknown, a gap. */
    private fun roughDay(d: LocalDate): SkiDay {
        val legs = ArrayList<DayLeg>()
        legs += lift(d, 9, 0, "Silvrettabahn", 940, "A1", Estimated.ALL)
        legs += run(d, 9, 15, "2", Grade.RED, 2.6, 440, 58, "Idalp", est = Estimated.PART)
        legs += DayLeg(LegType.LIFT, at(d, 9, 30), at(d, 9, 41), verticalM = 380.0)
        legs += run(d, 9, 45, null, null, 0.0, 380, null, unknown = true)
        legs += DayLeg(LegType.NO_POSITION, at(d, 10, 0), at(d, 10, 40), hasPoints = true)
        legs += lift(d, 10, 40, "Idjochbahn", 440, "B2")
        legs += run(d, 10, 52, "7", Grade.BLUE, 3.1, 440, 51, "Idalp")
        legs += DayLeg(LegType.NO_POSITION, at(d, 11, 5), at(d, 11, 50), hasPoints = false)
        legs += lift(d, 11, 50, "Flimjochbahn", 430, "B3")
        legs += run(d, 12, 2, "14a", Grade.BLACK, 2.2, 430, 49)
        return day(d, ischgl, legs)
    }

    private val d15: LocalDate = LocalDate.of(2026, 12, 15)

    /** The three holidays of the design. */
    private val designed: List<SkiDay> = buildList {
        for (i in 0 until 6) add(plain(LocalDate.of(2025, 3, 9).plusDays(i.toLong()), valThorens, if (i < 2) 12 else 11, 35.7, 7200.0))
        val anton = listOf(12, 11, 12, 11, 11)
        for (i in 0 until 5) add(plain(LocalDate.of(2026, 1, 18).plusDays(i.toLong()), stAnton, anton[i], 33.6, 6900.0, kmh = 55))
        add(plain(d15, ischgl, 13, 38.0, 7300.0))
        add(designDay(d15.plusDays(1)))
        add(plain(d15.plusDays(2), ischgl, 13, 39.0, 7100.0))
    }

    fun all(shoot: (String, Int, @Composable () -> Unit) -> Unit) {
        val tabsTrips: @Composable () -> Unit = { TabBar(Tab.Holidays) {} }
        val tabsStats: @Composable () -> Unit = { TabBar(Tab.Stats) {} }
        val later = LocalDate.of(2027, 2, 1)
        val synth = Synth.days()

        // "החופשות שלי"
        shoot("History", 844) { HistoryScreen(HistoryView(Loading.Ready, designed, later), HistoryActions(), tabsTrips) }
        shoot("History-progress", 844) { HistoryScreen(HistoryView(Loading.Ready, designed, d15.plusDays(3), missingAlways = true, building = true), HistoryActions(), tabsTrips) }
        shoot("History-empty", 844) { HistoryScreen(HistoryView(Loading.Ready, emptyList(), later), HistoryActions(), tabsTrips) }
        shoot("History-empty-missing", 844) { HistoryScreen(HistoryView(Loading.Ready, emptyList(), later, missingAlways = true), HistoryActions(), tabsTrips) }
        shoot("History-skeleton", 844) { HistoryScreen(HistoryView(Loading.Skeleton, emptyList(), later), HistoryActions(), tabsTrips) }
        shoot("History-failed", 844) { HistoryScreen(HistoryView(Loading.Failed, emptyList(), later), HistoryActions(), tabsTrips) }
        shoot("History-synth", 844) { HistoryScreen(HistoryView(Loading.Ready, synth, later), HistoryActions(), tabsTrips) }

        // "עמוד חופשה"
        val trip = Trips.group(designed).last()
        shoot("Trip", 1688) { TripScreen(TripView(Loading.Ready, trip), TripActions()) }
        val rough = Trips.group(listOf(plain(d15, ischgl, 13, 38.0, 7300.0), roughDay(d15.plusDays(1)))).last()
        shoot("Trip-estimated", 1688) { TripScreen(TripView(Loading.Ready, rough), TripActions()) }
        shoot("Trip-skeleton", 844) { TripScreen(TripView(Loading.Skeleton, null), TripActions()) }
        shoot("Trip-gone", 844) { TripScreen(TripView(Loading.Ready, null), TripActions()) }
        val synthTrip = Trips.group(synth).last()
        shoot("Trip-synth", 1688) { TripScreen(TripView(Loading.Ready, synthTrip), TripActions()) }

        // "ציר זמן של יום"
        shoot("Day", 1688) { DayLineScreen(DayLineView(Loading.Ready, trip, trip.days[1], DayPhase.Closed, later), DayLineActions()) }
        shoot("Day-rough", 1266) { DayLineScreen(DayLineView(Loading.Ready, rough, rough.days[1], DayPhase.Closed, later), DayLineActions()) }
        shoot("Day-live", 1266) { DayLineScreen(DayLineView(Loading.Ready, rough, rough.days[1], DayPhase.Live, rough.days[1].date), DayLineActions()) }
        shoot("Day-stopped", 1266) { DayLineScreen(DayLineView(Loading.Ready, rough, rough.days[1], DayPhase.Stopped, rough.days[1].date), DayLineActions()) }
        shoot("Day-skeleton", 844) { DayLineScreen(DayLineView(Loading.Skeleton, null, null), DayLineActions()) }
        shoot("Day-gone", 844) { DayLineScreen(DayLineView(Loading.Ready, null, null), DayLineActions()) }
        for ((i, d) in synthTrip.days.withIndex()) {
            shoot("Day-synth-${i + 1}", 1266) { DayLineScreen(DayLineView(Loading.Ready, synthTrip, d, DayPhase.Closed, later), DayLineActions()) }
        }

        // "סטטיסטיקות"
        shoot("Stats", 2110) { StatsScreen(StatsView(Loading.Ready, designed, StatsRange.ALL, later), StatsActions(), tabsStats) }
        shoot("Stats-season", 1688) { StatsScreen(StatsView(Loading.Ready, designed, StatsRange.SEASON, later), StatsActions(), tabsStats) }
        shoot("Stats-last", 1688) { StatsScreen(StatsView(Loading.Ready, designed, StatsRange.LAST_TRIP, later), StatsActions(), tabsStats) }
        shoot("Stats-empty", 844) { StatsScreen(StatsView(Loading.Ready, emptyList(), StatsRange.ALL, later), StatsActions(), tabsStats) }
        shoot("Stats-skeleton", 844) { StatsScreen(StatsView(Loading.Skeleton, emptyList(), StatsRange.ALL, later), StatsActions(), tabsStats) }
        shoot("Stats-synth", 1688) { StatsScreen(StatsView(Loading.Ready, synth, StatsRange.ALL, later), StatsActions(), tabsStats) }

        // More > "פיתוח" > the import
        shoot("Import", 844) { ImportScreen(ImportState.Idle, {}, {}) }
        shoot("Import-done", 844) { ImportScreen(ImportState.Done(added = 9, kept = 3, lines = 412_733, reading = false), {}, {}) }
        shoot("Import-failed", 844) { ImportScreen(ImportState.Failed, {}, {}) }
    }
}
