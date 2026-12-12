package app.skiin.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.skiin.R
import app.skiin.data.Launcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Notification channels and builders used by the tracking package.
 *
 * - Channel [CHANNEL_TRACKING] (IMPORTANCE_LOW): the ongoing foreground notification showing
 *   "points today + time of last fix"; tap -> `data.Launcher.pendingIntent(context)`.
 * - Channel [CHANNEL_ALERTS] (IMPORTANCE_HIGH): "tracking is NOT working - tap to fix";
 *   tap -> `data.Launcher.fixPendingIntent(context)`.
 * - Every call is guarded: POST_NOTIFICATIONS may be denied (API 33+), channels may be blocked.
 */
object Notifications {

    private const val TAG = "SkiIn"

    const val CHANNEL_TRACKING = "tracking"
    const val CHANNEL_ALERTS = "alerts"

    /** Notification id of the ongoing foreground notification. */
    const val ID_ONGOING = 1001

    /** Notification id of the "tracking is NOT working" alert. */
    const val ID_PROBLEM = 1002

    /** Do not re-post (and re-alert) the same problem more often than this. */
    private const val PROBLEM_REPOST_MS = 30 * 60 * 1000L

    @Volatile
    private var shownProblem: TrackingProblem = TrackingProblem.NONE

    @Volatile
    private var shownProblemAtElapsed = 0L

    /** Creates both channels (idempotent). Never throws. */
    @JvmStatic
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val tracking = NotificationChannel(
                CHANNEL_TRACKING,
                context.getString(R.string.channel_tracking_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.trk_channel_tracking_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val alerts = NotificationChannel(
                CHANNEL_ALERTS,
                context.getString(R.string.channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.trk_channel_alerts_desc)
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(tracking)
            nm.createNotificationChannel(alerts)
        } catch (t: Throwable) {
            Log.e(TAG, "ensureChannels failed", t)
        }
    }

    /**
     * Builds the ongoing foreground notification.
     * @param lastFixWallMs wall-clock ms of the last fix, 0 = none yet
     * @param problem NONE / NO_FIX only change the title; other problems show the "not working" title
     */
    @JvmStatic
    fun buildOngoing(
        context: Context,
        pointsToday: Long,
        lastFixWallMs: Long,
        mode: TrackingMode,
        problem: TrackingProblem,
    ): Notification {
        val title = context.getString(
            when (problem) {
                TrackingProblem.NONE -> R.string.trk_notif_title
                TrackingProblem.NO_FIX, TrackingProblem.POWER_SAVE -> R.string.trk_notif_title_nofix
                else -> R.string.trk_notif_title_problem
            }
        )
        val text = ongoingText(context, pointsToday, lastFixWallMs, mode)
        val b = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_stat_skiin)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setLocalOnly(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val pi = try {
            if (problem == TrackingProblem.NONE || problem == TrackingProblem.NO_FIX) {
                Launcher.pendingIntent(context)
            } else {
                Launcher.fixPendingIntent(context)
            }
        } catch (_: Throwable) {
            null
        }
        if (pi != null) b.setContentIntent(pi)
        return b.build()
    }

    /** The text line of the ongoing notification (also used to detect "nothing changed"). */
    @JvmStatic
    fun ongoingText(context: Context, pointsToday: Long, lastFixWallMs: Long, mode: TrackingMode): String {
        return try {
            if (lastFixWallMs <= 0L) {
                context.getString(R.string.trk_notif_text_waiting, pointsToday)
            } else {
                val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(lastFixWallMs))
                val res = if (mode == TrackingMode.SLOW) R.string.trk_notif_text_slow else R.string.trk_notif_text_fast
                val zone = zoneText(context)
                // (far from any resort the one-a-minute heartbeat is the rate, whatever the adaptive mode says)
                if (zone.isNotEmpty() && app.skiin.logic.LocationLogic.state.value.zone != app.skiin.logic.Zone.INSIDE) {
                    context.getString(R.string.trk_notif_text_fast, pointsToday, time) + " · " + zone
                } else if (zone.isNotEmpty()) {
                    context.getString(res, pointsToday, time) + " · " + zone
                } else {
                    context.getString(res, pointsToday, time)
                }
            }
        } catch (_: Throwable) {
            "$pointsToday"
        }
    }

    /** "In resort X" / "near X" / "outside ski areas - sparse sampling"; "" while the zone is not known. */
    @JvmStatic
    fun zoneText(context: Context): String = try {
        val s = app.skiin.logic.LocationLogic.state.value
        when {
            !s.known -> ""
            s.zone == app.skiin.logic.Zone.FAR -> context.getString(R.string.trk_zone_far)
            s.zone == app.skiin.logic.Zone.NEAR -> context.getString(R.string.trk_zone_near, s.resortName)
            s.inResort -> context.getString(R.string.trk_zone_inside, s.resortName)
            else -> ""
        }
    } catch (_: Throwable) {
        ""
    }

    /** Re-posts the ongoing notification with fresh content (only meaningful while the service is foreground). */
    @JvmStatic
    fun updateOngoing(context: Context, notification: Notification) {
        notifySafe(context, ID_ONGOING, notification)
    }

    /**
     * Posts / updates the high-priority "tracking is NOT working - tap to fix" notification.
     * The same problem is not re-posted more often than every 30 minutes (no alert spam).
     * [TrackingProblem.NONE] cancels it.
     * @param problem what is wrong (chooses the Hebrew text)
     */
    @JvmStatic
    fun showProblem(context: Context, problem: TrackingProblem) {
        if (problem == TrackingProblem.NONE) {
            cancelProblem(context)
            return
        }
        try {
            val now = SystemClock.elapsedRealtime()
            if (shownProblem == problem && now - shownProblemAtElapsed < PROBLEM_REPOST_MS) return
            ensureChannels(context)
            val text = context.getString(
                when (problem) {
                    TrackingProblem.NOT_RUNNING -> R.string.trk_problem_not_running
                    TrackingProblem.NO_PERMISSION -> R.string.trk_problem_no_permission
                    TrackingProblem.LOCATION_OFF -> R.string.trk_problem_location_off
                    TrackingProblem.NO_FIX -> R.string.trk_problem_no_fix
                    TrackingProblem.FGS_BLOCKED -> R.string.trk_problem_fgs_blocked
                    TrackingProblem.STORAGE -> R.string.trk_problem_storage
                    TrackingProblem.POWER_SAVE -> R.string.trk_problem_power_save
                    TrackingProblem.NONE -> R.string.trk_problem_not_running
                }
            )
            val b = NotificationCompat.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_skiin)
                .setContentTitle(context.getString(R.string.trk_problem_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(shownProblem == problem)
                .setAutoCancel(true)
            val pi = try {
                Launcher.fixPendingIntent(context)
            } catch (_: Throwable) {
                null
            }
            if (pi != null) b.setContentIntent(pi)
            notifySafe(context, ID_PROBLEM, b.build())
            shownProblem = problem
            shownProblemAtElapsed = now
        } catch (t: Throwable) {
            Log.e(TAG, "showProblem failed", t)
        }
    }

    /** Removes the problem notification. Never throws. */
    @JvmStatic
    fun cancelProblem(context: Context) {
        try {
            shownProblem = TrackingProblem.NONE
            shownProblemAtElapsed = 0L
            NotificationManagerCompat.from(context).cancel(ID_PROBLEM)
        } catch (t: Throwable) {
            Log.e(TAG, "cancelProblem failed", t)
        }
    }

    private fun notifySafe(context: Context, id: Int, n: Notification) {
        try {
            // Without POST_NOTIFICATIONS (API 33+) this is silently dropped or throws SecurityException.
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (t: Throwable) {
            Log.w(TAG, "notify($id) failed: $t")
        }
    }
}
