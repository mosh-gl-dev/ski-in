package app.skiin.onboard

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Reads from Android what is granted right now, and knows which Android screen fixes each permission. */
object PermAndroid {
    private fun has(c: Context, name: String) =
        ContextCompat.checkSelfPermission(c, name) == PackageManager.PERMISSION_GRANTED

    fun granted(c: Context): Set<Perm> {
        val out = HashSet<Perm>()
        val fine = has(c, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine) out.add(Perm.Fine)
        // before Android 10 there is no separate background permission
        if (if (Build.VERSION.SDK_INT >= 29) has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) else fine) out.add(Perm.Always)
        // before Android 13 notifications need no permission
        if (Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS)) out.add(Perm.Notify)
        val pm = c.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (try { pm?.isIgnoringBatteryOptimizations(c.packageName) == true } catch (_: Throwable) { false }) out.add(Perm.Battery)
        return out
    }

    /** Only approximate location was given. */
    fun coarseOnly(c: Context): Boolean =
        !has(c, Manifest.permission.ACCESS_FINE_LOCATION) && has(c, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** The Android permission names to ask for [p] in a window; empty when [p] is not asked that way on this version. */
    fun names(p: Perm): Array<String> = when (p) {
        Perm.Fine -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        Perm.Always -> if (Build.VERSION.SDK_INT >= 29) arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyArray()
        Perm.Notify -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        Perm.Battery -> emptyArray()
    }

    /** Android's own page of this app, where a permission that is no longer asked in a window is given. */
    fun appSettings(c: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName))

    /** Android's question "let the app run without battery limits?". */
    @SuppressLint("BatteryLife")
    fun batteryRequest(c: Context) =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName))

    /** The list of battery exemptions, for a phone that refuses the direct question. */
    fun batteryList() = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
}
