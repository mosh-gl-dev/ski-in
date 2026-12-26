package app.skiin.group

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.skiin.Prefs
import app.skiin.R
import app.skiin.settings.NoteChannels
import app.skiin.settings.NoteSwitch
import app.skiin.ui.MainActivity

/**
 * The notification "הודעה קולית מ[שם]" (spec 10, rule 8; spec 05, "ווקי-טוקי"): one at a time, replaced by the next
 * message, gone when the message was heard (from the strip, or by itself to its end). Its tap opens "הקבוצה שלי",
 * where the message plays from the strip "הודעה אחרונה". It goes to the channel "הודעות קבוצה וווקי-טוקי", which the
 * group's other notifications will share. Without Android's notification permission nothing is shown (rule 8).
 */
object WalkieNotes {
    /** The extra of the tap's intent, and its value that asks for the group screen (see [opensGroup]). */
    const val EXTRA_OPEN = "app.skiin.open"
    const val OPEN_GROUP = "group"

    /** Its own action and request code, so that its intent never replaces the extras of the recording's (RecNotes). */
    private const val ACTION_OPEN_GROUP = "app.skiin.action.OPEN_GROUP"
    private const val REQUEST_OPEN_GROUP = 40

    /** A tag of its own: the ids of RecNotes and GuideService stay out of the way. */
    private const val TAG = "walkie"
    private const val ID = 1
    private val CHANNEL = NoteSwitch.Group.channel

    /** The message id the shown notification is about; null when none is shown by this run of the app. */
    private var shownFor: String? = null

    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Android's permission, and the switch "הודעות קבוצה וווקי-טוקי" of the notifications screen (rule 8). */
    private fun allowed(c: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            Prefs(c).note(NoteSwitch.Group)

    private fun openGroup(c: Context): PendingIntent = PendingIntent.getActivity(
        c, REQUEST_OPEN_GROUP,
        Intent(c, MainActivity::class.java).setAction(ACTION_OPEN_GROUP).putExtra(EXTRA_OPEN, OPEN_GROUP)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** "הודעה קולית מ[שם]"; "הודעה קולית מהקבוצה" when the name is not known. */
    fun title(c: Context, name: String): String = when {
        name.isBlank() -> c.getString(R.string.walkie_note_group)
        WalkieRules.hebrewStart(name) -> c.getString(R.string.walkie_note_from, name)
        else -> c.getString(R.string.walkie_note_from_latin, name)
    }

    /**
     * Shows the notification of [l], in place of any earlier one. [alert]: with the channel's sound and vibration;
     * otherwise it only appears (see [WalkieRules.notificationAlerts]).
     */
    fun show(c: Context, l: LastVoice, alert: Boolean) {
        if (!allowed(c)) return
        try {
            NoteChannels.ensure(c, NoteSwitch.Group)
            val open = openGroup(c)
            // on a lock screen that hides private content: the line without the name
            val public = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle(c.getString(R.string.walkie_note_group))
                .setContentIntent(open)
                .build()
            val n = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle(title(c, l.name))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setWhen(l.t)
                .setShowWhen(true)
                .setSilent(!alert)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .build()
            manager(c).notify(TAG, ID, n)
            shownFor = l.id
        } catch (_: Throwable) {
        }
    }

    /** Takes the notification away; with [id], only when it is the notification of that message. */
    fun hide(c: Context, id: String? = null) {
        if (id != null && shownFor != null && shownFor != id) return
        try { manager(c).cancel(TAG, ID) } catch (_: Throwable) {}
        shownFor = null
    }

    /**
     * Whether the app is on the screen: its activity is in front and the screen is on. With the screen off or locked,
     * or another app in front, it is not, and a new message is told by the notification.
     */
    fun appOnScreen(c: Context): Boolean {
        val interactive = (c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        if (!interactive) return false
        val me = ActivityManager.RunningAppProcessInfo()
        return try {
            ActivityManager.getMyMemoryState(me)
            me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Whether [intent] is the tap of this notification, and not the same intent given again by the list of recent
     * apps (which would open the group screen on every later return to the app). For MainActivity: on a new intent,
     * and in onCreate when there is no saved state.
     */
    fun opensGroup(intent: Intent?): Boolean =
        intent != null && intent.getStringExtra(EXTRA_OPEN) == OPEN_GROUP &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
}
