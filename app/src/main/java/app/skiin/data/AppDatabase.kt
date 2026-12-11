package app.skiin.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Single Room database "skiin.db" (WAL). The local DB is the source of truth for everything.
 *
 * Schema changes MUST ship a Migration: destructive fallback is deliberately NOT enabled
 * (never lose data).
 */
@Database(
    entities = [PointEntity::class, EventEntity::class, DeviceEntity::class, MapEditEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun points(): PointDao
    abstract fun events(): EventDao
    abstract fun devices(): DeviceDao
    abstract fun mapEdits(): MapEditDao

    /**
     * Insert / update a device identity card only when [updatedMs] is newer than what we have
     * (or when we have nothing). Blank fields never overwrite non-blank ones. Blocking.
     */
    fun upsertDeviceIfNewer(deviceId: String, nickname: String, avatarJson: String, updatedMs: Long) {
        if (deviceId.isBlank()) return
        runInTransaction {
            val old = devices().get(deviceId)
            if (old == null) {
                devices().upsert(DeviceEntity(deviceId, nickname, avatarJson, updatedMs))
            } else if (updatedMs >= old.updatedMs) {
                devices().upsert(
                    DeviceEntity(
                        deviceId = deviceId,
                        nickname = nickname.ifBlank { old.nickname },
                        avatarJson = avatarJson.ifBlank { old.avatarJson },
                        updatedMs = updatedMs,
                    )
                )
            }
        }
    }

    /**
     * Merge rule for map edits coming from import / sync: unknown editId -> insert; known editId ->
     * replace only when the incoming record is newer (timeMs). Blocking.
     * @return true if the local DB changed
     */
    fun upsertMapEditIfNewer(edit: MapEditEntity): Boolean {
        var changed = false
        runInTransaction {
            val old = mapEdits().get(edit.editId)
            if (old == null || edit.timeMs > old.timeMs) {
                mapEdits().upsert(edit.copy(id = 0))
                changed = true
            }
        }
        return changed
    }

    companion object {
        const val DB_NAME = "skiin.db"

        @Volatile
        private var instance: AppDatabase? = null

        /** Process-wide singleton; safe to call from any thread. */
        @JvmStatic
        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { instance = it }
            }

        /**
         * Shared single-thread executor for small fire-and-forget writes (event log, identity cards).
         * The tracking service uses its own dedicated thread for fixes.
         */
        @JvmStatic
        val ioExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-db-io").apply { isDaemon = true } }
        }
    }
}
