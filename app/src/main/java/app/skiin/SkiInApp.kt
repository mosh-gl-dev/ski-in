package app.skiin

import android.app.Application
import android.util.Log
import app.skiin.data.DeviceIdentity
import app.skiin.sync.PushWake
import app.skiin.tracking.TrackingController

/**
 * Process entry point (owned by SCAFFOLD / INTEGRATE). Runs on EVERY process start, including
 * starts caused by the boot receiver, alarms, WorkManager and FCM, so it is the place where the
 * always-on machinery is re-armed. Everything is guarded: nothing here may crash the process.
 */
class SkiInApp : Application() {

    override fun onCreate() {
        super.onCreate()
        guarded("identity") { DeviceIdentity.persistSelfAsync(this) }
        // Re-arm watchdogs and (re)start tracking if it is enabled. Must not touch the network.
        guarded("tracking") { TrackingController.onAppStart(this) }
        // Runtime Firebase init (no google-services.json); no-op when not configured.
        guarded("push") { PushWake.initIfConfigured(this) }
        // Daily automatic export to Downloads while charging (WorkManager; a no-op when already scheduled).
        guarded("backup") { app.skiin.io.AutoBackup.schedule(this) }
        // Ready-made map content shipped with the app (lifts and places of a resort): once per phone, in the background.
        guarded("packs") { app.skiin.io.ContentPacks.importNewAsync(this) }
    }

    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e("SkiIn", "app start step failed: $what", t)
        }
    }
}
