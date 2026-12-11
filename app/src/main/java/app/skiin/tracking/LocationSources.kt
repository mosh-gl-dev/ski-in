package app.skiin.tracking

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * A stream of raw location fixes. Implementations deliver on the MAIN looper, never throw from
 * [start] / [stop] and may be started again after [stop].
 */
internal interface LocationSource {
    /** "fused" / "gps" - stored in Prefs.activeSource and in events. */
    val name: String

    /**
     * Requests updates every [intervalMs]. [onFix] gets every fix; [onFailure] is called (on the main
     * looper, possibly synchronously) when the request could not be registered.
     */
    fun start(intervalMs: Long, onFix: (Location, LocationSource) -> Unit, onFailure: (Throwable) -> Unit)

    /** Removes the updates. Idempotent. */
    fun stop()
}

/** Google Play Services fused provider: HIGH_ACCURACY, no batching, no distance filter. */
internal class FusedSource(context: Context) : LocationSource {

    override val name: String = NAME

    private val app = context.applicationContext
    private var client: FusedLocationProviderClient? = null
    private var callback: LocationCallback? = null

    @SuppressLint("MissingPermission")
    override fun start(
        intervalMs: Long,
        onFix: (Location, LocationSource) -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        stop()
        try {
            val c = LocationServices.getFusedLocationProviderClient(app)
            val cb = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    // Ignore late deliveries of a callback that was already replaced / removed.
                    if (callback !== this) return
                    for (loc in result.locations) {
                        if (loc != null) onFix(loc, this@FusedSource)
                    }
                }
            }
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(intervalMs)
                .setMaxUpdateDelayMillis(0L) // no batching
                .setMinUpdateDistanceMeters(0f)
                .setWaitForAccurateLocation(false)
                .build()
            client = c
            callback = cb
            c.requestLocationUpdates(request, cb, Looper.getMainLooper())
                .addOnFailureListener { e ->
                    if (callback === cb) onFailure(e)
                }
        } catch (t: Throwable) {
            // SecurityException (permission), IllegalStateException, missing Play Services classes ...
            stop()
            onFailure(t)
        }
    }

    override fun stop() {
        val c = client
        val cb = callback
        client = null
        callback = null
        if (c != null && cb != null) {
            try {
                c.removeLocationUpdates(cb)
            } catch (t: Throwable) {
                Log.w("SkiIn", "fused remove failed: $t")
            }
        }
    }

    companion object {
        const val NAME = "fused"

        /** True when Google Play Services is installed, enabled and recent enough. Never throws. */
        fun isAvailable(context: Context): Boolean = try {
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(context.applicationContext) == ConnectionResult.SUCCESS
        } catch (_: Throwable) {
            false
        }
    }
}

/** Plain platform GPS provider: the fallback when Play Services is missing or silent. */
internal class GpsSource(context: Context) : LocationSource {

    override val name: String = NAME

    private val app = context.applicationContext
    private var listener: LocationListener? = null

    @SuppressLint("MissingPermission")
    override fun start(
        intervalMs: Long,
        onFix: (Location, LocationSource) -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        stop()
        try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: throw IllegalStateException("no LocationManager")
            // Every method is overridden explicitly: on API < 30 they are abstract and a missing
            // override would crash with AbstractMethodError.
            val l = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (listener !== this) return
                    onFix(location, this@GpsSource)
                }

                override fun onLocationChanged(locations: List<Location>) {
                    if (listener !== this) return
                    for (loc in locations) onFix(loc, this@GpsSource)
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
                }

                override fun onProviderEnabled(provider: String) {
                }

                override fun onProviderDisabled(provider: String) {
                }
            }
            listener = l
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, l, Looper.getMainLooper())
        } catch (t: Throwable) {
            // SecurityException (permission), IllegalArgumentException (device without a GPS provider) ...
            stop()
            onFailure(t)
        }
    }

    override fun stop() {
        val l = listener
        listener = null
        if (l != null) {
            try {
                (app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.removeUpdates(l)
            } catch (t: Throwable) {
                Log.w("SkiIn", "gps remove failed: $t")
            }
        }
    }

    companion object {
        const val NAME = "gps"
    }
}
