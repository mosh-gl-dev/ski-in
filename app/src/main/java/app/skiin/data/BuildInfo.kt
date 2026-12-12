package app.skiin.data

import app.skiin.BuildConfig

/** Which build this is: version, short git hash ("+" = built from a modified tree) and build time. */
object BuildInfo {
    /** e.g. "77380e5+ 261212-1432" */
    val id: String get() = "${BuildConfig.GIT_HASH} ${BuildConfig.BUILD_TIME}"

    /** e.g. "1.1 (77380e5+ 261212-1432)": goes into the export header and the footer of the main screen. */
    val full: String get() = "${BuildConfig.VERSION_NAME} ($id)"
}
