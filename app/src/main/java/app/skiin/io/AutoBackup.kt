package app.skiin.io

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Prefs
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Safety net: once a day, while the phone is charging, the full CSV export is written to
 * Downloads/SkiIn as `skiin_auto_<nickname>_<id>_<date>.csv.gz`; the newest [KEEP] automatic files
 * are kept, older ones are removed (manual exports are never touched). If the app's data is ever
 * lost, the recordings up to last night are still in a plain file that survives an uninstall.
 *
 * Runs in WorkManager, completely outside the tracking service.
 */
object AutoBackup {
    private const val TAG = "SkiInBackup"
    const val UNIQUE_NAME = "skiin-auto-backup"
    const val PREFIX = "skiin_auto_"
    const val KEEP = 3
    private const val K_LAST_MS = "backup_last_ms"
    private const val K_LAST_NAME = "backup_last_name"
    private const val K_LAST_ERROR = "backup_last_error"
    private const val DOWNLOADS_SUBDIR = "SkiIn"

    /** Idempotent: keeps an already scheduled job (and its timing). Never throws. */
    @JvmStatic
    fun schedule(context: Context) {
        try {
            val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(24, TimeUnit.HOURS, 6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        } catch (t: Throwable) {
            Log.w(TAG, "schedule failed: $t")
        }
    }

    /** When the last automatic backup was written (UTC ms), 0 = never. */
    @JvmStatic
    fun lastBackupMs(context: Context): Long = try {
        Prefs(context).getLong(K_LAST_MS, 0L)
    } catch (_: Throwable) {
        0L
    }

    @JvmStatic
    fun lastBackupName(context: Context): String = try {
        Prefs(context).getString(K_LAST_NAME, "")
    } catch (_: Throwable) {
        ""
    }

    /** Blocking; never throws. @return the name of the file written to Downloads, or null on failure. */
    @JvmStatic
    fun runNow(context: Context): String? = synchronized(LOCK) { runLocked(context) }

    /** (one run at a time: the daily worker and the "back up now" row would delete each other's temporary file) */
    private val LOCK = Any()

    private fun runLocked(context: Context): String? {
        val app = context.applicationContext
        val prefs = Prefs(app)
        var tmp: File? = null
        try {
            val dir = File(app.cacheDir, "autobackup")
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw java.io.IOException("cannot create ${dir.path}")
            dir.listFiles()?.forEach { it.delete() }
            val name = PREFIX + CsvFormat.exportFileName(
                DeviceIdentity.fileSafeNickname(app), DeviceIdentity.shortId(app), System.currentTimeMillis(),
            ).removePrefix("skiin_")
            val file = File(dir, name)
            tmp = file
            val res = CsvExporter.writeTo(app, FileOutputStream(file))
            if (!res.ok) throw java.io.IOException(res.error ?: "export failed")
            val uri = CsvExporter.saveToDownloads(app, file) ?: throw java.io.IOException("cannot write to Downloads")
            file.delete()
            prefs.sp.edit().putLong(K_LAST_MS, System.currentTimeMillis()).putString(K_LAST_NAME, name).remove(K_LAST_ERROR).apply()
            val removed = prune(app)
            EventLog.log(app, EventType.EXPORT, "auto backup $name points=${res.points} bytes=${res.bytes} removedOld=$removed")
            Log.i(TAG, "backup written: $uri (${res.points} points, ${res.bytes} bytes), removed $removed old")
            return name
        } catch (t: Throwable) {
            try {
                tmp?.delete()
            } catch (_: Throwable) {
            }
            Log.w(TAG, "backup failed", t)
            try {
                prefs.putString(K_LAST_ERROR, "${t.javaClass.simpleName}: ${t.message ?: ""}")
                EventLog.log(app, EventType.ERROR, "auto backup failed: ${t.javaClass.simpleName}: ${t.message ?: ""}")
            } catch (_: Throwable) {
            }
            return null
        }
    }

    /** Removes all but the newest [KEEP] automatic backups of this app. @return how many were removed. */
    private fun prune(app: Context): Int {
        var removed = 0
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val ids = ArrayList<Long>()
                // (without storage permissions the query only returns the files this app created itself)
                app.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                    arrayOf("$PREFIX%"),
                    MediaStore.MediaColumns.DATE_ADDED + " DESC, " + MediaStore.MediaColumns._ID + " DESC",
                )?.use { c ->
                    while (c.moveToNext()) ids.add(c.getLong(0))
                }
                for (i in KEEP until ids.size) {
                    try {
                        if (app.contentResolver.delete(ContentUris.withAppendedId(collection, ids[i]), null, null) > 0) removed++
                    } catch (t: Throwable) {
                        Log.w(TAG, "cannot remove an old backup: $t")
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOADS_SUBDIR)
                val files = dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) }?.sortedByDescending { it.name } ?: emptyList()
                for (i in KEEP until files.size) if (files[i].delete()) removed++
            }
        } catch (t: Throwable) {
            Log.w(TAG, "prune failed: $t")
        }
        return removed
    }
}

/** The daily job of [AutoBackup] (constraint: charging). */
class AutoBackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result =
        if (AutoBackup.runNow(applicationContext) != null) Result.success() else if (runAttemptCount < 2) Result.retry() else Result.success()
}
