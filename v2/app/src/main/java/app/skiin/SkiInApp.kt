package app.skiin

import android.app.Application

class SkiInApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // anonymous segments left from an earlier run go out now, not at the next recording (rule 9)
        runCatching { app.skiin.segments.AnonSegments.resend(this) }
        runCatching { app.skiin.settings.NoteSync.resend(this) }
    }
}
