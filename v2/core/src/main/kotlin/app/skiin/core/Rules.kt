package app.skiin.core

/**
 * Every number that changes behaviour, once, by name (spec: 10-rules-constants).
 * Screens and services read them from here and never hold a number of their own.
 */
object Rules {
    /** A position is usable when its reported accuracy is this good or better, in metres. */
    const val USABLE_ACCURACY_M = 25f

    /** Recording sample rate while moving. */
    const val SAMPLE_MOVING_MS = 1_000L

    /** An altitude-only record is written this often, with or without a position. */
    const val BARO_RECORD_MS = 5_000L

    /** Recording target: a usable position in at least this share of the 5-second windows. */
    const val TARGET_WINDOW_MS = 5_000L
    const val TARGET_WINDOW_SHARE = 0.90

    /** The service writes its state (screen, doze, power saving, satellites) this often. */
    const val HEARTBEAT_MS = 60_000L

    /** Buffered recording lines reach the disk at least this often. */
    const val FLUSH_MS = 5_000L
}
