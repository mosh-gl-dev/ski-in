package app.skiin.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction

/** A day's date with what it was computed from: enough to see whether it must be computed again. */
data class DayStamp(val date: String, val stamp: String, val rulesVersion: Int)

/** Reads and writes the processed days. A day is always replaced whole, with its rows. */
@Dao
abstract class DayDao {
    @Query("SELECT * FROM day ORDER BY date")
    abstract suspend fun days(): List<DayRow>

    @Query("SELECT * FROM leg ORDER BY date, startMs")
    abstract suspend fun legs(): List<LegRow>

    @Query("SELECT * FROM pause ORDER BY date, startMs")
    abstract suspend fun pauses(): List<PauseRow>

    @Query("SELECT * FROM holiday ORDER BY firstDate")
    abstract suspend fun holidays(): List<HolidayRow>

    @Query("SELECT date, stamp, rulesVersion FROM day")
    abstract suspend fun stamps(): List<DayStamp>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putDay(day: DayRow)

    @Insert
    protected abstract suspend fun putLegs(legs: List<LegRow>)

    @Insert
    protected abstract suspend fun putPauses(pauses: List<PauseRow>)

    @Insert
    protected abstract suspend fun putHolidays(holidays: List<HolidayRow>)

    @Query("DELETE FROM day WHERE date = :date")
    abstract suspend fun deleteDay(date: String)

    @Query("DELETE FROM holiday")
    protected abstract suspend fun clearHolidays()

    @Query("UPDATE day SET holiday = NULL")
    protected abstract suspend fun clearDayHolidays()

    @Query("UPDATE day SET holiday = :holiday WHERE date IN (:dates)")
    protected abstract suspend fun setHoliday(holiday: String, dates: List<String>)

    /**
     * The stored day stays as it is and only what it was computed from changes: it was computed again and the
     * result was not taken (NoSiteDays.kept).
     */
    @Query("UPDATE day SET stamp = :stamp, rulesVersion = :rulesVersion WHERE date = :date")
    abstract suspend fun keepDay(date: String, stamp: String, rulesVersion: Int)

    /** Stores a day in place of whatever was stored for its date. */
    @Transaction
    open suspend fun replaceDay(day: DayRow, legs: List<LegRow>, pauses: List<PauseRow>) {
        deleteDay(day.date)
        putDay(day)
        putLegs(legs)
        putPauses(pauses)
    }

    /** Stores the grouping of the ski days into holidays in place of the old one. [days] are the dates of each holiday. */
    @Transaction
    open suspend fun replaceHolidays(holidays: List<HolidayRow>, days: Map<String, List<String>>) {
        clearHolidays()
        clearDayHolidays()
        putHolidays(holidays)
        for ((id, dates) in days) setHoliday(id, dates)
    }
}

/**
 * The database of processed days. It holds nothing that cannot be built again from the raw recording files, so
 * a change of its tables needs no migration: the old content is dropped and the days are computed again.
 */
@Database(entities = [DayRow::class, LegRow::class, PauseRow::class, HolidayRow::class], version = 1, exportSchema = true)
abstract class HistoryDb : RoomDatabase() {
    abstract fun days(): DayDao

    companion object {
        const val NAME = "history.db"

        fun open(context: Context): HistoryDb =
            Room.databaseBuilder(context.applicationContext, HistoryDb::class.java, NAME)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
