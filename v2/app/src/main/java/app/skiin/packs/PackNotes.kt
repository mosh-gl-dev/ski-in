package app.skiin.packs

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.packs.QueueItem
import app.skiin.settings.NoteChannels
import app.skiin.settings.NoteSwitch
import app.skiin.site.SiteNotes
import app.skiin.sites.SiteText
import app.skiin.ui.MainActivity

/**
 * The two notifications of the downloads (spec 10, rule 8): "התקדמות הורדת מפה" while a download runs (no switch,
 * not quieted at night, decision 52 of spec 10) and "המפה של [מדינה] ירדה" at the end of a download the user started
 * while the app is not on the screen (the switch "מפות", quiet from 22:00 to 07:00). Both open "מפות ואחסון".
 */
object PackNotes {
    /** The extra of the intent that opens "מפות ואחסון" (read by [opensPacks]). */
    const val EXTRA_OPEN = "app.skiin.packs.OPEN"
    private const val CHANNEL_PROGRESS = "pack_progress"
    private const val ID_PROGRESS = 7301
    private const val ID_DONE = 7302

    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun permitted(c: Context) =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Does [intent] ask for "מפות ואחסון" (a tap on one of these notifications). */
    fun opensPacks(intent: Intent?): Boolean = intent?.getBooleanExtra(EXTRA_OPEN, false) == true

    private fun open(c: Context): PendingIntent = PendingIntent.getActivity(
        c, ID_PROGRESS,
        // a new start of the activity: the shell routes home first, so that back from "מפות ואחסון" leads home
        Intent(c, MainActivity::class.java).putExtra(EXTRA_OPEN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** "מוריד את המפה של [מדינה] · [N]%" of the first running country; gone when nothing runs. */
    fun progress(c: Context, running: List<QueueItem>, progress: Map<String, PackProgress>) {
        try {
            val first = running.sortedBy { it.order }.firstOrNull { it.country != null }
            if (first == null || !permitted(c)) {
                manager(c).cancel(ID_PROGRESS)
                return
            }
            if (Build.VERSION.SDK_INT >= 26 && manager(c).getNotificationChannel(CHANNEL_PROGRESS) == null) {
                manager(c).createNotificationChannel(
                    NotificationChannel(CHANNEL_PROGRESS, c.getString(R.string.pack_note_channel), NotificationManager.IMPORTANCE_LOW),
                )
            }
            val pct = progress[first.target]?.percent ?: 0
            val n = NotificationCompat.Builder(c, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle(c.getString(R.string.pack_note_progress, SiteText.country(first.country!!), pct))
                .setProgress(100, pct, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(open(c))
                .build()
            manager(c).notify(ID_PROGRESS, n)
        } catch (_: Throwable) {
        }
    }

    /** "המפה של [מדינה] ירדה". */
    fun done(c: Context, cc: String) {
        if (!permitted(c) || !Prefs(c).note(NoteSwitch.Maps) || SiteNotes.quietNow()) return
        try {
            NoteChannels.ensure(c, NoteSwitch.Maps)
            val n = NotificationCompat.Builder(c, NoteSwitch.Maps.channel)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle(c.getString(R.string.pack_note_done, SiteText.country(cc)))
                .setAutoCancel(true)
                .setContentIntent(open(c))
                .build()
            manager(c).notify(ID_DONE, n)
        } catch (_: Throwable) {
        }
    }
}
