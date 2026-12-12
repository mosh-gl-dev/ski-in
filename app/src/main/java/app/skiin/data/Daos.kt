package app.skiin.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * All DAO methods are BLOCKING (no suspend) on purpose: callers run them on their own
 * background thread / Dispatchers.IO. Room throws IllegalStateException if called on the main thread.
 */
@Dao
interface PointDao {

    /** @return new row id, or -1 if (deviceId,timeMs) already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(point: PointEntity): Long

    /** Runs in one transaction. @return row ids, -1 for ignored duplicates. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAll(points: List<PointEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM points")
    fun count(): Long

    @Query("SELECT COUNT(*) FROM points WHERE timeMs >= :sinceMs")
    fun countSince(sinceMs: Long): Long

    @Query("SELECT COUNT(*) FROM points WHERE deviceId = :deviceId")
    fun countForDevice(deviceId: String): Long

    @Query("SELECT COUNT(*) FROM points WHERE deviceId = :deviceId AND timeMs >= :sinceMs")
    fun countForDeviceSince(deviceId: String, sinceMs: Long): Long

    @Query("SELECT COALESCE(MAX(id), 0) FROM points")
    fun maxId(): Long

    /** Newest point by time, any device. */
    @Query("SELECT * FROM points ORDER BY timeMs DESC LIMIT 1")
    fun lastPoint(): PointEntity?

    @Query("SELECT * FROM points WHERE deviceId = :deviceId ORDER BY timeMs DESC LIMIT 1")
    fun lastPointForDevice(deviceId: String): PointEntity?

    /**
     * Mean (ellipsoid altitude - MSL altitude) per 1 degree cell, from the fixes that carry both.
     * The viewer uses it to bring fixes that only have the ellipsoid altitude onto the MSL datum.
     */
    @Query(
        "SELECT ROUND(lat) AS latCell, ROUND(lon) AS lonCell, AVG(alt - mslAlt) AS offsetM, COUNT(*) AS n " +
            "FROM points WHERE alt IS NOT NULL AND mslAlt IS NOT NULL GROUP BY ROUND(lat), ROUND(lon)"
    )
    fun geoidOffsets(): List<GeoidCell>

    /** Newest [n] points of a device, newest first (e.g. n=2 to derive a heading). */
    @Query("SELECT * FROM points WHERE deviceId = :deviceId ORDER BY timeMs DESC LIMIT :n")
    fun lastPointsForDevice(deviceId: String, n: Int): List<PointEntity>

    /** Cursor paging for export: rows with id > [afterId], ascending id. Empty list = done. */
    @Query("SELECT * FROM points WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageAfter(afterId: Long, limit: Int): List<PointEntity>

    /** Cursor paging restricted to one device (sync upload of this device's own points). */
    @Query("SELECT * FROM points WHERE deviceId = :deviceId AND id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageAfterForDevice(deviceId: String, afterId: Long, limit: Int): List<PointEntity>

    /** Light cursor paging for the viewer (all accuracies). */
    @Query(
        "SELECT id, deviceId, timeMs, lat, lon, alt, mslAlt, hAcc, speed, bearing, isMock " +
            "FROM points WHERE id > :afterId ORDER BY id ASC LIMIT :limit"
    )
    fun litePageAfter(afterId: Long, limit: Int): List<PointLite>

    /** Light cursor paging for the viewer, only fixes with hAcc <= [maxHAcc] (null hAcc excluded). */
    @Query(
        "SELECT id, deviceId, timeMs, lat, lon, alt, mslAlt, hAcc, speed, bearing, isMock " +
            "FROM points WHERE id > :afterId AND hAcc IS NOT NULL AND hAcc <= :maxHAcc " +
            "ORDER BY id ASC LIMIT :limit"
    )
    fun litePageAfterFiltered(afterId: Long, limit: Int, maxHAcc: Double): List<PointLite>

    /**
     * Newest good moving fixes of one device inside a box that carry only an ellipsoid altitude
     * (for measuring its altitude datum against official run elevations, logic.AltitudeBias).
     */
    @Query(
        "SELECT id, deviceId, timeMs, lat, lon, alt, mslAlt, hAcc, speed, bearing, isMock FROM points " +
            "WHERE deviceId = :deviceId AND mslAlt IS NULL AND alt IS NOT NULL AND hAcc IS NOT NULL AND hAcc <= 12 " +
            "AND speed > 2 AND lat BETWEEN :south AND :north AND lon BETWEEN :west AND :east " +
            "ORDER BY id DESC LIMIT :limit"
    )
    fun ellipsoidSample(deviceId: String, south: Double, north: Double, west: Double, east: Double, limit: Int): List<PointLite>

    @Query("SELECT COUNT(*) FROM points WHERE hAcc IS NOT NULL AND hAcc <= :maxHAcc")
    fun countFiltered(maxHAcc: Double): Long

    /** Fix times (ascending) of one device since [sinceMs]; feed to [Gaps.compute]. */
    @Query("SELECT timeMs FROM points WHERE deviceId = :deviceId AND timeMs >= :sinceMs ORDER BY timeMs ASC")
    fun timesSince(deviceId: String, sinceMs: Long): List<Long>

    @Query(
        "SELECT deviceId AS deviceId, COUNT(*) AS pointCount, MIN(timeMs) AS firstTimeMs, MAX(timeMs) AS lastTimeMs " +
            "FROM points GROUP BY deviceId ORDER BY deviceId"
    )
    fun deviceSummaries(): List<DeviceSummary>

    /** Latest point of every device (one row per device). */
    @Query(
        "SELECT p.* FROM points p JOIN (SELECT deviceId AS d, MAX(timeMs) AS t FROM points GROUP BY deviceId) m " +
            "ON p.deviceId = m.d AND p.timeMs = m.t"
    )
    fun latestPerDevice(): List<PointEntity>

    @Query("DELETE FROM points WHERE deviceId = :deviceId")
    fun deleteByDevice(deviceId: String): Int
}

@Dao
interface EventDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(event: EventEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAll(events: List<EventEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM events")
    fun count(): Long

    @Query("SELECT * FROM events WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageAfter(afterId: Long, limit: Int): List<EventEntity>

    @Query("SELECT * FROM events WHERE deviceId = :deviceId AND id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageAfterForDevice(deviceId: String, afterId: Long, limit: Int): List<EventEntity>

    /** Newest first. */
    @Query("SELECT * FROM events ORDER BY timeMs DESC, id DESC LIMIT :limit")
    fun recent(limit: Int): List<EventEntity>

    @Query("SELECT * FROM events WHERE timeMs >= :sinceMs ORDER BY timeMs ASC, id ASC")
    fun since(sinceMs: Long): List<EventEntity>

    @Query("DELETE FROM events WHERE deviceId = :deviceId")
    fun deleteByDevice(deviceId: String): Int
}

@Dao
interface DeviceDao {

    /** Insert or fully replace the identity card. Prefer [AppDatabase.upsertDeviceIfNewer]. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(device: DeviceEntity)

    @Query("SELECT * FROM devices WHERE deviceId = :deviceId")
    fun get(deviceId: String): DeviceEntity?

    @Query("SELECT * FROM devices ORDER BY nickname, deviceId")
    fun all(): List<DeviceEntity>

    @Query("DELETE FROM devices WHERE deviceId = :deviceId")
    fun delete(deviceId: String): Int
}

@Dao
interface MapEditDao {

    /** @return row id or -1 if this editId already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(edit: MapEditEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAll(edits: List<MapEditEntity>): List<Long>

    /**
     * Replace by editId (used when the author changes or withdraws a suggestion). Pass a copy with
     * id = 0 so the row gets a NEW id and is picked up again by id-cursor based sync;
     * to withdraw: upsert(old.copy(id = 0, deleted = true, timeMs = now)).
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(edit: MapEditEntity): Long

    @Query("SELECT * FROM map_edits WHERE deleted = 0 ORDER BY timeMs ASC")
    fun allActive(): List<MapEditEntity>

    @Query("SELECT * FROM map_edits WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    fun pageAfter(afterId: Long, limit: Int): List<MapEditEntity>

    @Query("SELECT COUNT(*) FROM map_edits WHERE deleted = 0")
    fun countActive(): Long

    @Query("SELECT * FROM map_edits WHERE editId = :editId")
    fun get(editId: String): MapEditEntity?

    @Query("DELETE FROM map_edits WHERE deviceId = :deviceId")
    fun deleteByDevice(deviceId: String): Int
}
