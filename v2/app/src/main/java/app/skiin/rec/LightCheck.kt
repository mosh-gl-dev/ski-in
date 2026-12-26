package app.skiin.rec

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.skiin.core.Rules
import java.util.concurrent.Executor

/**
 * The light check: one position, used once and never saved. It takes a position the phone already has when
 * that is fresh; otherwise it asks the network for a coarse one, and asks the satellites only when
 * [sharper] says the coarse one is not enough. It gives up after [Rules.CHECK_FIX_TIMEOUT_MS] in all.
 */
object LightCheck {
    private val main = Handler(Looper.getMainLooper())

    /** [done] is called once, on the main thread, with the position or with null. */
    @SuppressLint("MissingPermission")
    fun run(context: Context, sharper: (Location) -> Boolean, done: (Location?) -> Unit) {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null || (!fine && !coarse)) {
            done(null)
            return
        }
        val deadline = SystemClock.elapsedRealtime() + Rules.CHECK_FIX_TIMEOUT_MS
        val providers = try { lm.getProviders(true) } catch (_: Throwable) { emptyList<String>() }

        fun finish(l: Location?) = main.post { done(l) }

        fun satellites(fallback: Location?) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (!fine || LocationManager.GPS_PROVIDER !in providers || left < 1000) finish(fallback)
            else once(lm, LocationManager.GPS_PROVIDER, left) { finish(it ?: fallback) }
        }

        fresh(lm, providers)?.let { l ->
            if (sharper(l)) satellites(l) else finish(l)
            return
        }
        val soft = when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers -> LocationManager.FUSED_PROVIDER
            LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (soft == null) satellites(null)
        else once(lm, soft, Rules.CHECK_FIX_TIMEOUT_MS / 2) { l -> if (l == null || sharper(l)) satellites(l) else finish(l) }
    }

    /** The newest position any provider already holds, when it is at most [Rules.CHECK_FIX_MAX_AGE_MS] old. */
    @SuppressLint("MissingPermission")
    private fun fresh(lm: LocationManager, providers: List<String>): Location? {
        var best: Location? = null
        for (p in providers + LocationManager.PASSIVE_PROVIDER) {
            val l = try { lm.getLastKnownLocation(p) } catch (_: Throwable) { null } ?: continue
            val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
            if (age > Rules.CHECK_FIX_MAX_AGE_MS || !l.hasAccuracy()) continue
            if (best == null || l.accuracy < best.accuracy) best = l
        }
        return best
    }

    /** One position from [provider], or null after [timeoutMs] or when Android refuses. [done] is called once. */
    @SuppressLint("MissingPermission")
    private fun once(lm: LocationManager, provider: String, timeoutMs: Long, done: (Location?) -> Unit) {
        var open = true
        var cancel: () -> Unit = {}
        fun end(l: Location?) {
            if (!open) return
            open = false
            cancel()
            done(l)
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val signal = CancellationSignal()
                cancel = { signal.cancel() }
                lm.getCurrentLocation(provider, signal, Executor { main.post(it) }) { l -> end(l) }
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) = end(location)

                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
                    }

                    override fun onProviderEnabled(provider: String) {
                    }

                    override fun onProviderDisabled(provider: String) {
                    }
                }
                cancel = { try { lm.removeUpdates(listener) } catch (_: Throwable) {} }
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }
            main.postDelayed({ end(null) }, timeoutMs)
        } catch (_: Throwable) {
            // no permission in the background, or the provider is gone
            end(null)
        }
    }
}
