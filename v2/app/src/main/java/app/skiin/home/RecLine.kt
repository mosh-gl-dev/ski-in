package app.skiin.home

import app.skiin.core.sites.RecMode

/** What the status strip of a home screen says about the recording (spec 03, "מצבים ותנאים"). */
enum class RecLine {
    /** Recording now: green, with "עצור". */
    Recording,
    /** Not recording until the user continues: with "המשך". */
    Stopped,
    /** Far from the resorts and asleep: calm, no button. */
    Far,
    /** Inside the recording range, before arriving: calm, "בודקת רק אם הגעת לאתר". */
    Checking,
    /** The phone's location switch is off: a warning that opens Android's location settings. */
    LocationOff,
    /** A permission is missing: a warning that opens the permission checks. */
    PermissionMissing,
    ;

    companion object {
        /**
         * Chooses the line from the state of the recording ([mode]) and from whether it is running now
         * ([recording]). Warnings are shown only inside the recording range, because far from the resorts
         * nothing is recorded anyway. [pretend] is the development switch "כאילו אני באתר": outside a stay it
         * offers "המשך", which records by hand wherever the phone is.
         * While recording, a missing permission still wins: it is what stops the recording once the screen goes
         * off, so it must be seen now. "עצור" stays on the permanent notification.
         */
        fun of(recording: Boolean, mode: RecMode, pretend: Boolean, locationOn: Boolean, missing: Int): RecLine = when {
            recording && missing > 0 -> PermissionMissing
            recording -> Recording
            mode == RecMode.Stopped -> Stopped
            mode == RecMode.Sleeping && !pretend -> Far
            !locationOn -> LocationOff
            missing > 0 -> PermissionMissing
            pretend && (mode == RecMode.Sleeping || mode == RecMode.Checking) -> Stopped
            else -> Checking
        }
    }
}
