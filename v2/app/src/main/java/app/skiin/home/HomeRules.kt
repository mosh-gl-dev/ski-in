package app.skiin.home

/** The numbers of the home screens that are not in core Rules. */
object HomeRules {
    /** Not in the spec: the hour labels under the day's line, before "עכשיו" (the design shows three). */
    const val LINE_MARKS = 3

    /** Spec 03, line 63: "המספרים של היום מתעדכנים בפתיחת המסך וכל 30 שניות כשהוא מוצג". */
    const val TODAY_REFRESH_MS = 30_000L
}
