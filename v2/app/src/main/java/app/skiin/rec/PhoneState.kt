package app.skiin.rec

import android.content.Context
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager

/** What the phone is doing that can hurt the recording. Read fresh each time; never throws. */
data class PhoneState(
    val screenOn: Boolean,
    val doze: Boolean,
    val lightDoze: Boolean,
    val powerSave: Boolean,
    /** PowerManager.LOCATION_MODE_*: what battery saver does to positioning. -1 when unknown. */
    val locationSaveMode: Int,
    val batteryExempt: Boolean,
    val locationOn: Boolean,
) {
    fun detail(): String =
        "screen=${if (screenOn) "on" else "off"} doze=$doze light=$lightDoze saver=$powerSave" +
            " locMode=$locationSaveMode exempt=$batteryExempt locOn=$locationOn"

    companion object {
        fun read(context: Context): PhoneState {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            fun <T> safe(default: T, f: () -> T): T = try { f() } catch (_: Throwable) { default }
            return PhoneState(
                screenOn = safe(true) { pm?.isInteractive ?: true },
                doze = safe(false) { pm?.isDeviceIdleMode ?: false },
                lightDoze = safe(false) { Build.VERSION.SDK_INT >= 33 && pm?.isDeviceLightIdleMode == true },
                powerSave = safe(false) { pm?.isPowerSaveMode ?: false },
                locationSaveMode = safe(-1) { if (Build.VERSION.SDK_INT >= 28) pm?.locationPowerSaveMode ?: -1 else -1 },
                batteryExempt = safe(false) { pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false },
                locationOn = safe(true) {
                    if (Build.VERSION.SDK_INT >= 28) lm?.isLocationEnabled ?: true
                    else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) ?: true
                },
            )
        }
    }
}
