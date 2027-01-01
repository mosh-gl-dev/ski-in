package app.skiin.history

import app.skiin.ui.IconDef

/** The icons that only "הגלישות שלי" uses, copied from the sources of its four designs. */
object HistoryIcons {
    val Play = IconDef("M8.5 5.5v13l10-6.5z", filled = true)
    val Bolt = IconDef("M13 3L5 14h6l-1 7 8-11h-6z")
    val LongRun = IconDef("M6 4c6 3-3 6 3 9s-2 5 4 7M17 16l-4 4.2 5 .8")
    val Trophy = IconDef("M7 4h10v5a5 5 0 0 1-10 0zM7 6H4c0 3 1.2 4.5 3.4 4.8M17 6h3c0 3-1.2 4.5-3.4 4.8M12 14v4M8.5 20h7")
    val ChevronDown = IconDef("M6 9l6 6 6-6")
    /** Not in the designs (the travel of a holiday came after them): a plane from above, in the line style of the others. */
    val Plane = IconDef("M12 3v18M12 8.5l-8.5 6M12 8.5l8.5 6M12 18l-3.5 2.5M12 18l3.5 2.5")
    /** Towards the day before: the mirror of the chevron that leads forward. */
    val ChevronBack = IconDef("M9 6l6 6-6 6", directional = true)

    val Descent = IconDef("M4 5l14 14M18 10v9H9")
    val Turns = IconDef("M8 3c-3 4 5 6 2 10s4 5 6 8")
    val Gondola = IconDef("M3 7l18-3M12 5.5V10M9 10h6a3 3 0 0 1 3 3v4a3 3 0 0 1-3 3H9a3 3 0 0 1-3-3v-4a3 3 0 0 1 3-3zM6 15h12")
    val LiftLine = IconDef("M4 19L20 5M2.5 19a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0zM18.5 5a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0zM11 13v3.5h4")
    val Gauge = IconDef("M4 18a9 9 0 1 1 16 0M12 14l4-5")
    val Peak = IconDef("M3 20 L9.5 8 L13 13.5 L15.5 10 L21 20 Z M9.5 8V3")
    val Summit = IconDef("M3 20 L9.5 8 L13 13.5 L15.5 10 L21 20 Z M9.5 8V3l3.5 1.5L9.5 6")
    val Way = IconDef("M4 5a2 2 0 1 0 4 0a2 2 0 1 0-4 0zM16 19a2 2 0 1 0 4 0a2 2 0 1 0-4 0zM8 5h7a3 3 0 0 1 0 6H9a3 3 0 0 0 0 6h7")
}
