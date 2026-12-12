package app.skiin.health

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import app.skiin.R
import app.skiin.data.Prefs
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import java.util.Locale

/** Stable ids of the checklist rows, in display order. */
enum class HealthId {
    /** 1. Precise (fine) location permission. */
    FINE_LOCATION,

    /** 2. "Allow all the time" background location (two-step flow; only requestable after FINE is granted). */
    BACKGROUND_LOCATION,

    /** 3. Notifications permission (API 33+; always ok below). */
    NOTIFICATIONS,

    /** 4. Battery optimisation exemption. */
    BATTERY_OPTIMIZATION,

    /** 5. Location services enabled + high accuracy. */
    LOCATION_SERVICES,

    /** 6. OEM-specific battery / autostart step (manual confirmation). */
    OEM_BATTERY,

    /** 7. Tip: lock the app in recents (manual confirmation). */
    RECENTS_LOCK,

    /** 8. Free space on the internal storage (read-only StatFs; red under 1 GB). Not critical. */
    FREE_STORAGE,
}

/** How the UI fixes a red row. */
sealed class HealthFix {
    /** Nothing to do (row is informational or already ok). */
    object None : HealthFix()

    /**
     * Request these runtime permissions with ActivityResultContracts.RequestMultiplePermissions.
     * If the system no longer shows the dialog (permanently denied), the UI falls back to [fallback].
     */
    class RequestPermissions(val permissions: Array<String>, val fallback: List<Intent>) : HealthFix()

    /** Try startActivity on each intent in order inside try/catch; the first one that starts wins. */
    class OpenIntents(val intents: List<Intent>) : HealthFix()

    /** Call [HealthChecks.resolveLocationSettings] from the activity. */
    object ResolveLocationSettings : HealthFix()
}

/**
 * One checklist row.
 * @param title short Hebrew title
 * @param explanation Hebrew explanation / instructions (may be multi-line)
 * @param ok green (true) / red (false)
 * @param critical false for tips that must not turn the main status red (OEM step, recents lock)
 * @param fixLabel Hebrew label of the fix button ("" = no button)
 * @param manual true when the state cannot be detected: the UI shows an extra "done" checkbox/button that
 *        calls [HealthChecks.setManualDone]
 */
data class HealthItem(
    val id: HealthId,
    val title: String,
    val explanation: String,
    val ok: Boolean,
    val critical: Boolean,
    val fixLabel: String,
    val fix: HealthFix,
    val manual: Boolean = false,
)

/**
 * Pure, side-effect-free evaluation of the onboarding / health checklist + the intents that fix each
 * item. No dependency on the ui package; Hebrew texts come from res/values/strings_tracking.xml.
 * Every method is safe to call from any thread and never throws.
 */
object HealthChecks {

    private const val TAG = "SkiIn"

    /** All 7 rows in [HealthId] order, freshly evaluated (cheap; call from onResume on the main thread). */
    @JvmStatic
    fun evaluate(context: Context): List<HealthItem> {
        val out = ArrayList<HealthItem>(7)
        for (id in HealthId.values()) {
            val item = try {
                evaluateOne(context, id)
            } catch (t: Throwable) {
                Log.e(TAG, "health $id failed", t)
                // Never hide a row: show it red with the universal fallback.
                HealthItem(
                    id = id,
                    title = id.name,
                    explanation = "",
                    ok = false,
                    critical = id.ordinal <= HealthId.LOCATION_SERVICES.ordinal,
                    fixLabel = safeString(context, R.string.health_fix_open_settings),
                    fix = HealthFix.OpenIntents(listOf(appDetailsIntent(context))),
                )
            }
            out.add(item)
        }
        return out
    }

    /** True when every `critical` row is ok (rows 1-5). */
    @JvmStatic
    fun allCriticalOk(context: Context): Boolean = evaluate(context).none { it.critical && !it.ok }

    @JvmStatic
    fun hasFineLocation(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION)

    /** Fine OR coarse: the minimum for starting a location-type foreground service. */
    @JvmStatic
    fun hasAnyLocation(context: Context): Boolean =
        hasFineLocation(context) || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** "Allow all the time". Always true below API 29 (no separate permission there). */
    @JvmStatic
    fun hasBackgroundLocation(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return hasAnyLocation(context)
        return granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    /** POST_NOTIFICATIONS granted (API 33+) and notifications not blocked for the app. */
    @JvmStatic
    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) return false
        return try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Throwable) {
            true
        }
    }

    @JvmStatic
    fun isIgnoringBatteryOptimizations(context: Context): Boolean = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Throwable) {
        false
    }

    /** Location master switch is on (LocationManagerCompat.isLocationEnabled). */
    @JvmStatic
    fun isLocationEnabled(context: Context): Boolean = try {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        lm != null && LocationManagerCompat.isLocationEnabled(lm)
    } catch (_: Throwable) {
        // Unknown: do not raise a false alarm.
        true
    }

    /**
     * Location switch on AND satellite positioning usable (GPS provider enabled; on API < 28 the
     * location mode must be "high accuracy").
     */
    @JvmStatic
    @Suppress("DEPRECATION")
    fun isLocationHighAccuracy(context: Context): Boolean {
        if (!isLocationEnabled(context)) return false
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            val hasGps = try {
                lm.allProviders.contains(LocationManager.GPS_PROVIDER)
            } catch (_: Throwable) {
                true
            }
            if (hasGps && !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return false
            if (Build.VERSION.SDK_INT < 28) {
                val mode = Settings.Secure.getInt(
                    context.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY,
                )
                return mode == Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
            }
            true
        } catch (_: Throwable) {
            true
        }
    }

    /** True while the device-wide battery saver is on (it may cut GPS with the screen off). */
    @JvmStatic
    fun isPowerSaveMode(context: Context): Boolean = try {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    } catch (_: Throwable) {
        false
    }

    /**
     * Row 5 fix: checks LocationSettingsRequest(HIGH_ACCURACY) through SettingsClient and, when a
     * resolution is available, shows the system dialog via startResolutionForResult(activity, requestCode).
     * Falls back to Settings.ACTION_LOCATION_SOURCE_SETTINGS. Never throws.
     */
    @JvmStatic
    fun resolveLocationSettings(activity: Activity, requestCode: Int) {
        try {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).build()
            val settingsRequest = LocationSettingsRequest.Builder()
                .addLocationRequest(request)
                .setAlwaysShow(true)
                .build()
            LocationServices.getSettingsClient(activity)
                .checkLocationSettings(settingsRequest)
                .addOnSuccessListener {
                    // Play Services is satisfied; if the platform switch still looks off, open settings.
                    if (!isLocationHighAccuracy(activity)) openLocationSettings(activity)
                }
                .addOnFailureListener { e ->
                    if (e is ResolvableApiException) {
                        try {
                            e.startResolutionForResult(activity, requestCode)
                        } catch (t: Throwable) {
                            openLocationSettings(activity)
                        }
                    } else {
                        openLocationSettings(activity)
                    }
                }
        } catch (t: Throwable) {
            // Play Services missing / broken.
            openLocationSettings(activity)
        }
    }

    /** Opens the system location settings screen (fallback: app details). Never throws. */
    @JvmStatic
    fun openLocationSettings(context: Context) {
        startFirst(context, locationSettingsIntents(context))
    }

    /** Persists the manual confirmation of [HealthId.OEM_BATTERY] / [HealthId.RECENTS_LOCK] (Prefs). */
    @JvmStatic
    fun setManualDone(context: Context, id: HealthId, done: Boolean) {
        try {
            val prefs = Prefs(context)
            when (id) {
                HealthId.OEM_BATTERY -> prefs.oemStepDone = done
                HealthId.RECENTS_LOCK -> prefs.recentsLockDone = done
                else -> Unit
            }
        } catch (t: Throwable) {
            Log.e(TAG, "setManualDone failed", t)
        }
    }

    /**
     * Best-effort deep links to the OEM battery / autostart screen for this manufacturer, most specific
     * first, always ending with the app-details settings screen. The targets are explicit components
     * that may not exist (or may not be exported) on a given firmware: start each inside try/catch
     * (see [startFirst]); do not use resolveActivity (the manifest declares no package queries).
     */
    @JvmStatic
    fun oemIntents(context: Context): List<Intent> {
        val out = ArrayList<Intent>()
        try {
            val pkg = context.packageName
            when (oemFamily()) {
                Oem.SAMSUNG -> {
                    out += component("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
                    out += component("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")
                    out += component("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity")
                    out += component("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
                }

                Oem.XIAOMI -> {
                    out += component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                    out += component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                        .putExtra("package_name", pkg)
                        .putExtra("package_label", appLabel(context))
                    out += component("com.miui.securitycenter", "com.miui.powercenter.PowerSettings")
                }

                Oem.HUAWEI -> {
                    out += component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                    out += component("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
                    out += component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
                    out += component("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                    out += component("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity")
                }

                Oem.OPPO -> {
                    out += component("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                    out += component("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")
                    out += component("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
                    out += component("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")
                    out += component("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
                    out += component("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")
                }

                Oem.VIVO -> {
                    out += component("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                    out += component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
                    out += component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
                    out += component("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity")
                }

                Oem.OTHER -> Unit
            }
            // Generic, documented screens before the last resort.
            out += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } catch (t: Throwable) {
            Log.e(TAG, "oemIntents failed", t)
        }
        out += appDetailsIntent(context)
        return out
    }

    /** Intent to the system "App info" screen of this app (universal fallback). */
    @JvmStatic
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Helper for executing [HealthFix.OpenIntents]: tries startActivity on each intent in order inside
     * try/catch; the first one that starts wins.
     * @return true if one of them started
     */
    @JvmStatic
    fun startFirst(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (t: Throwable) {
                // ActivityNotFoundException, SecurityException (not exported / needs permission) ...
                Log.w(TAG, "fix intent failed: ${intent.component ?: intent.action}: $t")
            }
        }
        return false
    }

    /** Lower-case manufacturer family name for diagnostics ("samsung", "xiaomi", ... , "other"). */
    @JvmStatic
    fun oemName(): String = oemFamily().name.lowercase(Locale.US)

    // ------------------------------------------------------------------ rows

    private fun evaluateOne(context: Context, id: HealthId): HealthItem = when (id) {
        HealthId.FINE_LOCATION -> {
            val ok = hasFineLocation(context)
            val coarseOnly = !ok && hasAnyLocation(context)
            HealthItem(
                id = id,
                title = context.getString(R.string.health_fine_title),
                explanation = context.getString(
                    if (coarseOnly) R.string.health_fine_expl_coarse else R.string.health_fine_expl
                ),
                ok = ok,
                critical = true,
                fixLabel = if (ok) "" else context.getString(R.string.health_fix_grant),
                fix = if (ok) {
                    HealthFix.None
                } else {
                    HealthFix.RequestPermissions(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                        listOf(appDetailsIntent(context)),
                    )
                },
            )
        }

        HealthId.BACKGROUND_LOCATION -> {
            val ok = hasBackgroundLocation(context)
            val fine = hasFineLocation(context)
            val expl = when {
                Build.VERSION.SDK_INT < 29 -> R.string.health_background_expl_old
                !fine -> R.string.health_background_expl_need_fine
                else -> R.string.health_background_expl
            }
            val fix: HealthFix = when {
                ok -> HealthFix.None
                // Step 1 first: Android refuses the background request until foreground location is granted.
                !fine -> HealthFix.RequestPermissions(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    listOf(appDetailsIntent(context)),
                )
                // Step 2: requested ALONE. API 29 shows a dialog, API 30+ jumps to the permission
                // screen where the user picks "Allow all the time".
                Build.VERSION.SDK_INT >= 29 -> HealthFix.RequestPermissions(
                    arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                    listOf(appDetailsIntent(context)),
                )

                else -> HealthFix.OpenIntents(listOf(appDetailsIntent(context)))
            }
            HealthItem(
                id = id,
                title = context.getString(R.string.health_background_title),
                explanation = context.getString(expl),
                ok = ok,
                critical = true,
                fixLabel = if (ok) "" else context.getString(
                    if (fine) R.string.health_fix_background else R.string.health_fix_grant
                ),
                fix = fix,
            )
        }

        HealthId.NOTIFICATIONS -> {
            val ok = hasNotificationPermission(context)
            val runtimeMissing =
                Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)
            val settings = notificationSettingsIntents(context)
            val fix: HealthFix = when {
                ok -> HealthFix.None
                runtimeMissing -> HealthFix.RequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), settings)
                else -> HealthFix.OpenIntents(settings)
            }
            HealthItem(
                id = id,
                title = context.getString(R.string.health_notifications_title),
                explanation = context.getString(
                    if (!ok && !runtimeMissing) R.string.health_notifications_expl_blocked
                    else R.string.health_notifications_expl
                ),
                ok = ok,
                critical = true,
                fixLabel = if (ok) "" else context.getString(R.string.health_fix_notifications),
                fix = fix,
            )
        }

        HealthId.BATTERY_OPTIMIZATION -> {
            val ok = isIgnoringBatteryOptimizations(context)
            var expl = context.getString(R.string.health_battery_expl)
            if (isPowerSaveMode(context)) expl += context.getString(R.string.health_battery_expl_power_save)
            HealthItem(
                id = id,
                title = context.getString(R.string.health_battery_title),
                explanation = expl,
                ok = ok,
                critical = true,
                fixLabel = if (ok) "" else context.getString(R.string.health_fix_battery),
                fix = if (ok) HealthFix.None else HealthFix.OpenIntents(batteryIntents(context)),
            )
        }

        HealthId.LOCATION_SERVICES -> {
            val ok = isLocationHighAccuracy(context)
            HealthItem(
                id = id,
                title = context.getString(R.string.health_location_title),
                explanation = context.getString(R.string.health_location_expl),
                ok = ok,
                critical = true,
                fixLabel = if (ok) "" else context.getString(R.string.health_fix_location),
                fix = if (ok) HealthFix.None else HealthFix.ResolveLocationSettings,
            )
        }

        HealthId.OEM_BATTERY -> {
            val done = Prefs(context).oemStepDone
            val expl = when (oemFamily()) {
                Oem.SAMSUNG -> R.string.health_oem_expl_samsung
                Oem.XIAOMI -> R.string.health_oem_expl_xiaomi
                Oem.HUAWEI -> R.string.health_oem_expl_huawei
                Oem.OPPO -> R.string.health_oem_expl_oppo
                Oem.VIVO -> R.string.health_oem_expl_vivo
                Oem.OTHER -> R.string.health_oem_expl_generic
            }
            HealthItem(
                id = id,
                title = context.getString(R.string.health_oem_title),
                explanation = context.getString(expl),
                ok = done,
                critical = false,
                // The button stays available after "done" so the user can re-check the setting.
                fixLabel = context.getString(R.string.health_fix_oem),
                fix = HealthFix.OpenIntents(oemIntents(context)),
                manual = true,
            )
        }

        HealthId.RECENTS_LOCK -> {
            HealthItem(
                id = id,
                title = context.getString(R.string.health_recents_title),
                explanation = context.getString(R.string.health_recents_expl),
                ok = Prefs(context).recentsLockDone,
                critical = false,
                fixLabel = "",
                fix = HealthFix.None,
                manual = true,
            )
        }

        HealthId.FREE_STORAGE -> {
            val free = freeStorageBytes(context)
            val ok = free < 0L || free >= MIN_FREE_BYTES
            // (a left-to-right isolate: "102.0 GB" must not be reordered inside the Hebrew title)
            val gb = "\u2066" + (if (free < 0L) "?" else String.format(java.util.Locale.US, "%.1f", free / 1e9)) + " GB\u2069"
            HealthItem(
                id = id,
                title = context.getString(R.string.health_storage_title, gb),
                explanation = context.getString(if (ok) R.string.health_storage_expl_ok else R.string.health_storage_expl_low),
                ok = ok,
                critical = false,
                fixLabel = if (ok) "" else context.getString(R.string.health_fix_open_settings),
                fix = if (ok) {
                    HealthFix.None
                } else {
                    HealthFix.OpenIntents(
                        listOf(
                            Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            appDetailsIntent(context),
                        )
                    )
                },
            )
        }
    }

    /** Under this much free space the storage row is red. */
    const val MIN_FREE_BYTES = 1_000_000_000L

    /** Free bytes where the database lives (read-only StatFs); -1 when it cannot be read. */
    @JvmStatic
    fun freeStorageBytes(context: Context): Long = try {
        android.os.StatFs(context.filesDir.absolutePath).availableBytes
    } catch (_: Throwable) {
        -1L
    }

    // ------------------------------------------------------------------ intents

    @SuppressLint("BatteryLife")
    private fun batteryIntents(context: Context): List<Intent> = listOf(
        // The one-tap system dialog (allowed: the app is sideloaded and declares the permission).
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:" + context.packageName)),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appDetailsIntent(context),
    )

    private fun notificationSettingsIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        appDetailsIntent(context),
    )

    private fun locationSettingsIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        appDetailsIntent(context),
    )

    private fun component(pkg: String, cls: String): Intent =
        Intent().setComponent(ComponentName(pkg, cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun appLabel(context: Context): String = try {
        context.applicationInfo.loadLabel(context.packageManager).toString()
    } catch (_: Throwable) {
        "SkiIn"
    }

    // ------------------------------------------------------------------ helpers

    private enum class Oem { SAMSUNG, XIAOMI, HUAWEI, OPPO, VIVO, OTHER }

    private fun oemFamily(): Oem {
        val m = ((Build.MANUFACTURER ?: "") + " " + (Build.BRAND ?: "")).lowercase(Locale.US)
        return when {
            "samsung" in m -> Oem.SAMSUNG
            "xiaomi" in m || "redmi" in m || "poco" in m -> Oem.XIAOMI
            "huawei" in m || "honor" in m -> Oem.HUAWEI
            "oppo" in m || "realme" in m || "oneplus" in m -> Oem.OPPO
            "vivo" in m || "iqoo" in m -> Oem.VIVO
            else -> Oem.OTHER
        }
    }

    private fun granted(context: Context, permission: String): Boolean = try {
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private fun safeString(context: Context, id: Int): String = try {
        context.getString(id)
    } catch (_: Throwable) {
        ""
    }
}
