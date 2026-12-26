package app.skiin.settings

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/**
 * The Android side of [NoteSwitch]: its channels, whether Android would show anything, and the system screens the
 * notifications screen opens. Every notification with a switch makes its channel here, so the channel always has
 * the switch's name and id.
 */
object NoteChannels {
    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Makes the channel of [s]; making it again only refreshes its name (Android keeps what the user set). */
    fun ensure(c: Context, s: NoteSwitch) {
        try {
            manager(c).createNotificationChannel(NotificationChannel(s.channel, c.getString(s.title), s.importance))
        } catch (_: Throwable) {
        }
    }

    /** All five, so that each can be found in the system settings and its screen opened before it ever posted. */
    fun ensureAll(c: Context) = NoteSwitch.entries.forEach { ensure(c, it) }

    /** Android's notification permission, and the app's notifications not turned off as a whole. */
    fun permission(c: Context): Boolean = try {
        NotificationManagerCompat.from(c).areNotificationsEnabled()
    } catch (_: Throwable) {
        false
    }

    /** The switches whose channel the user blocked in the system settings. */
    fun blocked(c: Context): Set<NoteSwitch> = try {
        val m = manager(c)
        NoteSwitch.entries.filter { m.getNotificationChannel(it.channel)?.importance == NotificationManager.IMPORTANCE_NONE }.toSet()
    } catch (_: Throwable) {
        emptySet()
    }

    /** Android's screen of the channel of [s]. */
    fun channelScreen(c: Context, s: NoteSwitch): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, s.channel)

    /** Android's notification settings of the app ("פתח הגדרות"). */
    fun appScreen(c: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
}
