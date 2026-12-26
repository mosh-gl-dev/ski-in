package app.skiin.rec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.settings.NoteChannels
import app.skiin.settings.NoteSwitch
import app.skiin.ui.MainActivity

/**
 * The notifications of the recording, with the texts of the spec (10, rule 8): the permanent one of the
 * service, and "הגעה לאתר", "ההקלטה הסתיימה", "ההקלטה נעצרה", the reminder after a stop by hand and
 * "הקלטה חסומה". None of them shows a position, a speed or a name of a person.
 */
object RecNotes {
    const val ID_RECORDING = 1
    private const val ID_ARRIVED = 2
    private const val ID_ENDED = 3
    private const val ID_STOPPED = 4
    private const val ID_REMINDER = 5
    private const val ID_BLOCKED = 6

    /**
     * The quiet channel of the permanent notification; the channel of the switch "מצב ההקלטה" ("ההקלטה הסתיימה" and
     * the reminder); and one for those without a switch (arrival, stopped, blocked), so that blocking the switch's
     * channel in the system settings cannot hide them (spec 11: they "אינן ניתנות לכיבוי מכאן").
     */
    private const val CH_RECORDING = "recording"
    private val CH_STATE = NoteSwitch.Rec.channel
    private const val CH_ALERTS = "rec_alerts"

    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun channels(c: Context) {
        val nm = manager(c)
        nm.createNotificationChannel(NotificationChannel(CH_RECORDING, c.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, c.getString(R.string.note_channel_rec_alerts), NotificationManager.IMPORTANCE_DEFAULT))
        NoteChannels.ensure(c, NoteSwitch.Rec)
    }

    /** The switch "מצב ההקלטה" of the notifications screen (rule 8): off, its two notifications are not posted. */
    private fun switchOn(c: Context) = Prefs(c).note(NoteSwitch.Rec)

    private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun service(c: Context, code: Int, action: String, foreground: Boolean): PendingIntent {
        val intent = Intent(c, RecordingService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (foreground) PendingIntent.getForegroundService(c, code, intent, flags) else PendingIntent.getService(c, code, intent, flags)
    }

    private fun resumeAction(c: Context) =
        Notification.Action.Builder(null, c.getString(R.string.resume), service(c, 2, RecordingService.ACTION_RESUME, foreground = true)).build()

    private fun state(c: Context, text: String, channel: String = CH_ALERTS): Notification.Builder {
        channels(c)
        return Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(text)
            .setStyle(Notification.BigTextStyle().setBigContentTitle(text))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
    }

    private fun show(c: Context, id: Int, n: Notification) {
        try { manager(c).notify(id, n) } catch (_: Throwable) {}
    }

    private fun hide(c: Context, id: Int) {
        try { manager(c).cancel(id) } catch (_: Throwable) {}
    }

    /**
     * The permanent notification: "סקי-אין מקליט את יום הגלישה ב[שם האתר]" with "עצור". Outside a stay
     * ([site] empty) it says so: with "דגימה מלאה בכל מקום" in the spec's words, by hand in the old ones.
     */
    fun recording(c: Context, site: String, fullSampling: Boolean): Notification {
        channels(c)
        val title = when {
            site.isNotEmpty() -> c.getString(R.string.note_rec_at, site)
            fullSampling -> c.getString(R.string.note_rec_far)
            else -> c.getString(R.string.notif_title)
        }
        return Notification.Builder(c, CH_RECORDING)
            // without this Android 12 and later may show the notification of a starting service only after ten seconds
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(title)
            .setContentText(c.getString(R.string.note_rec_text))
            .setContentIntent(openApp(c))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, c.getString(R.string.stop), service(c, 1, RecordingService.ACTION_USER_STOP, foreground = false)).build())
            .build()
    }

    /** Puts the permanent notification back, with the current site; the service must be running. */
    fun refreshRecording(c: Context, site: String, fullSampling: Boolean) = show(c, ID_RECORDING, recording(c, site, fullSampling))

    /** "הגעת ל[שם האתר]. לחץ כדי להתחיל להקליט": the tap opens the app, and the opening starts the recording. */
    fun arrived(c: Context, site: String) = show(c, ID_ARRIVED, state(c, c.getString(R.string.note_arrived, site)).build())

    /** The anchor moved before the app was opened: the arrival notification, if it is still shown, names the new site, silently. */
    fun renameArrived(c: Context, site: String) {
        val shown = try { manager(c).activeNotifications.any { it.id == ID_ARRIVED } } catch (_: Throwable) { false }
        if (shown && site.isNotEmpty()) show(c, ID_ARRIVED, state(c, c.getString(R.string.note_arrived, site)).setOnlyAlertOnce(true).build())
    }

    fun hideArrived(c: Context) = hide(c, ID_ARRIVED)

    /** "התרחקת מ[שם האתר]. ההקלטה נעצרה, וימי הגלישה נשמרו". */
    fun ended(c: Context, site: String) {
        if (switchOn(c)) show(c, ID_ENDED, state(c, c.getString(R.string.note_ended, site), CH_STATE).build())
    }

    /** "ההקלטה נעצרה" with "המשך", for [Rules.STOPPED_NOTE_MS]: only after "עצור" of the permanent notification. */
    fun stopped(c: Context) = show(
        c, ID_STOPPED,
        state(c, c.getString(R.string.note_stopped)).addAction(resumeAction(c)).setTimeoutAfter(Rules.STOPPED_NOTE_MS).build(),
    )

    /** "ההקלטה עדיין עצורה. להמשיך להקליט היום?" with "המשך". */
    fun reminder(c: Context) {
        if (switchOn(c)) show(c, ID_REMINDER, state(c, c.getString(R.string.note_reminder), CH_STATE).addAction(resumeAction(c)).build())
    }

    fun hideStopped(c: Context) {
        hide(c, ID_STOPPED)
        hide(c, ID_REMINDER)
    }

    /** "ההקלטה לא פועלת: [הסיבה]"; it stays until the block is gone. */
    fun blocked(c: Context, reason: String) = show(
        c, ID_BLOCKED,
        state(c, c.getString(R.string.note_blocked, reason)).setOngoing(true).setAutoCancel(false).build(),
    )

    fun hideBlocked(c: Context) = hide(c, ID_BLOCKED)
}
