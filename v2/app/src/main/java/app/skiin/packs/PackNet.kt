package app.skiin.packs

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import app.skiin.core.packs.PackNet

/** What the download rules ask of the phone: the kind of network it is on, and the free room for the packs. */
object PackNets {
    /**
     * The network now. Reading it needs ACCESS_NETWORK_STATE; without it (a build whose manifest lacks the line) the
     * phone is taken to be on mobile data, so nothing downloads on a network the user did not approve.
     */
    fun now(ctx: Context): PackNet = try {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        when {
            caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> PackNet.None
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> PackNet.Wifi
            else -> PackNet.Cellular
        }
    } catch (_: SecurityException) {
        PackNet.Cellular
    } catch (_: Throwable) {
        PackNet.None
    }

    /** Free bytes where the packs are written (the app's private files). */
    fun freeBytes(ctx: Context): Long = try {
        StatFs(ctx.applicationContext.filesDir.path).availableBytes
    } catch (_: Throwable) {
        Long.MAX_VALUE
    }
}
