package app.skiin

import android.app.Application

class SkiInApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // anonymous segments left from an earlier run go out now, not at the next recording (rule 9)
        runCatching { app.skiin.segments.AnonSegments.resend(this) }
        runCatching { app.skiin.settings.NoteSync.resend(this) }
        // the acceptance of the terms and the saved plans that did not reach the server go now, and when an account appears
        runCatching { app.skiin.account.TermsSync.start(this) }
        runCatching { app.skiin.planner.PlanSync.start(this) }
        // a camera shot a process death left is taken into its form or deleted
        runCatching { app.skiin.community.recoverPhotoShot(this) }
        // a map download the closing of the app cut goes on in any process of the app, also one started by the boot
        runCatching { app.skiin.packs.PackDownloads.resumeSaved(this) }
        // the background jobs: the daily backup, the queue of added items, a map download that was cut
        runCatching { app.skiin.work.WorkPlan.schedule(this) }
    }
}
