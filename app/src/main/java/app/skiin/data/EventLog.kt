package app.skiin.data

import android.content.Context
import android.util.Log

/**
 * Fire-and-forget diagnostic event logger. NEVER throws, never blocks the caller
 * (writes happen on [AppDatabase.ioExecutor]). Safe from any thread including main.
 */
object EventLog {

    private const val TAG = "SkiIn"

    @Volatile
    private var lastTimeMs = 0L

    /** Logs an event for THIS device with the current time. */
    @JvmStatic
    @JvmOverloads
    fun log(context: Context, type: String, detail: String = "") {
        val app = context.applicationContext
        // Keep (deviceId,timeMs,type) unique even for bursts within the same millisecond.
        val now = synchronized(this) {
            var t = System.currentTimeMillis()
            if (t <= lastTimeMs) t = lastTimeMs + 1
            lastTimeMs = t
            t
        }
        try {
            Log.i(TAG, "event $type $detail")
            AppDatabase.ioExecutor.execute {
                try {
                    AppDatabase.get(app).events().insert(
                        EventEntity(
                            deviceId = DeviceIdentity.deviceId(app),
                            timeMs = now,
                            type = type,
                            detail = detail.take(2000),
                        )
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "event insert failed", t)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "event log failed", t)
        }
    }

    /** Convenience: logs a throwable as "<where>: <class>: <message>". */
    @JvmStatic
    fun error(context: Context, where: String, t: Throwable) {
        log(context, EventType.ERROR, "$where: ${t.javaClass.simpleName}: ${t.message ?: ""}")
    }
}
