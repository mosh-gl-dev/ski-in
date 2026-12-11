package app.skiin.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Generic "open the host app" PendingIntents, so that data/tracking/health/io/sync never reference
 * ui/.. classes (keeps them extractable as a library, e.g. for a Unity front-end).
 */
object Launcher {

    /** Package-internal action handled by the checklist screen (declared in the manifest). */
    const val ACTION_FIX_TRACKING = "app.skiin.action.FIX_TRACKING"

    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    /** Intent that opens the app's launcher activity (whatever it is), or null if there is none. */
    @JvmStatic
    fun launchIntent(context: Context): Intent? = try {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
    } catch (_: Throwable) {
        null
    }

    /** PendingIntent for the ongoing notification tap: opens the app. Null only if no launcher exists. */
    @JvmStatic
    @JvmOverloads
    fun pendingIntent(context: Context, requestCode: Int = 1): PendingIntent? {
        val intent = launchIntent(context) ?: return null
        return try {
            PendingIntent.getActivity(context, requestCode, intent, FLAGS)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * PendingIntent for "tracking is NOT working - tap to fix": opens the checklist screen if the host
     * app declares [ACTION_FIX_TRACKING], otherwise falls back to the launcher activity.
     */
    @JvmStatic
    @JvmOverloads
    fun fixPendingIntent(context: Context, requestCode: Int = 2): PendingIntent? {
        return try {
            val fix = Intent(ACTION_FIX_TRACKING).setPackage(context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val resolved = context.packageManager.resolveActivity(fix, 0)
            val intent = if (resolved != null) fix else (launchIntent(context) ?: return null)
            PendingIntent.getActivity(context, requestCode, intent, FLAGS)
        } catch (_: Throwable) {
            pendingIntent(context, requestCode)
        }
    }
}
