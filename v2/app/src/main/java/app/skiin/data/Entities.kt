package app.skiin.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// The tables of the database of processed days. Everything in them is derived from the raw recording files and
// can be thrown away and built again at any time (HistoryStore); the raw files are the truth and are never changed.

/** One recorded day: where it was, what it was computed from, and its numbers. */
@Entity(tableName = "day")
data class DayRow(
    /** The calendar day by the clock of the site, "2026-12-16". */
    @PrimaryKey val date: String,
    /** The site as it was named when the day was computed; empty when the day was at no site with a map. */
    val siteKey: String,
    val siteHe: String,
    val siteEn: String,
    val country: String,
    val siteLat: Double,
    val siteLon: Double,
    val zone: String,
    /** What the day was computed from: the recording files (name, size, time) and the version of the rules. */
    val stamp: String,
    val rulesVersion: Int,
    val computedMs: Long,
    val lastPointMs: Long,
    /** Spec "יום גלישה": at least one descent. */
    val skiDay: Boolean,
    val runs: Int,
    val lifts: Int,
    val skiM: Double,
    val descentM: Double,
    val liftM: Double,
    val estimatedM: Double,
    val netSkiMs: Long,
    val blueM: Double,
    val redM: Double,
    val blackM: Double,
    val topAltM: Double?,
    /** The holiday the day belongs to ([HolidayRow.id]); null for a day that is no ski day. */
    val holiday: String?,
)

/** A lift ride or a counted descent of a day. */
@Entity(
    tableName = "leg",
    foreignKeys = [ForeignKey(entity = DayRow::class, parentColumns = ["date"], childColumns = ["date"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("date")],
)
data class LegRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val date: String,
    /** "LIFT" or "DESCENT". */
    val kind: String,
    val startMs: Long,
    val endMs: Long,
    /** The lift or the run in the site document. */
    val refId: String?,
    val sign: String?,
    val name: String?,
    val grade: String?,
    val down: Boolean,
    val lengthM: Double,
    val estimatedM: Double,
    val verticalM: Double,
    val unknownVerticalM: Double,
    val movingMs: Long,
    /** Average speed over a whole continuous descent, km/h. There is no other speed. */
    val avgKmh: Int?,
    /** "NONE", "PART" or "ALL". */
    val estimated: String,
    val routeUnknown: Boolean,
)

/** A rest of a day, or a gap that could not be told to be anything. */
@Entity(
    tableName = "pause",
    foreignKeys = [ForeignKey(entity = DayRow::class, parentColumns = ["date"], childColumns = ["date"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("date")],
)
data class PauseRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val date: String,
    /** "REST" or "NO_POSITION". */
    val kind: String,
    val startMs: Long,
    val endMs: Long,
    /** The place of the map a rest was at. */
    val placeId: String?,
    val placeName: String?,
    /** A gap: the recording has points in it, only no usable position. */
    val hasPoints: Boolean,
)

/** A holiday: which days it holds, and its totals as they were when it was last grouped. */
@Entity(tableName = "holiday")
data class HolidayRow(
    /** The date of its first ski day. */
    @PrimaryKey val id: String,
    val firstDate: String,
    val lastDate: String,
    val siteKey: String,
    val siteHe: String,
    val days: Int,
    val runs: Int,
    val lifts: Int,
    val skiM: Double,
    val descentM: Double,
    val liftM: Double,
    val netSkiMs: Long,
)
