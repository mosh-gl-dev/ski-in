package app.skiin.home

/** What the status strip of a home screen says about the recording (spec 03, "מצבים ותנאים"). */
enum class RecLine {
    /** Recording now: green, with "עצור". */
    Recording,
    /** Not recording until the user continues: with "המשך". */
    Stopped,
    /** Far from the resorts and asleep: calm, no button. */
    Far,
    /** The phone's location switch is off: a warning that opens Android's location settings. */
    LocationOff,
    /** A permission is missing: a warning that opens the permission checks. */
    PermissionMissing,
    ;

    companion object {
        /**
         * Chooses the line. Warnings are shown only on the home screen of a resort, because far from the
         * resorts nothing is recorded anyway. Until arrival at a resort is detected, "in a resort and not
         * recording" is shown as stopped, with "המשך" to start.
         */
        fun of(recording: Boolean, stoppedByUser: Boolean, inResort: Boolean, locationOn: Boolean, missing: Int): RecLine = when {
            recording -> Recording
            inResort && !locationOn -> LocationOff
            inResort && missing > 0 -> PermissionMissing
            stoppedByUser || inResort -> Stopped
            else -> Far
        }
    }
}
