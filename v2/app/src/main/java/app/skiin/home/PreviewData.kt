package app.skiin.home

import app.skiin.ui.FaceColors
import app.skiin.ui.Ink

// PREVIEW DATA. Everything in this file is made up.
// Whether the phone is at a resort, which one, and what the recording does are real now (rec/PlaceState).
// The group, today's figures, the last holiday and the downloaded maps are not built yet. Until they are,
// the home screens, "עוד" and the settings get them from here: [HomePreview.empty] is what a real user has today
// (no group, no ski day, no holiday), and [HomePreview.designed] is the sample of the design canvas, used by the
// screen pictures and by the switch "נתוני הדגמה" under More > "פיתוח". Screens hold none of these values themselves.
// When a real source exists, it produces a [HomeData] and this file is deleted.

/** What a piece of the day's time line was. */
enum class SegKind { Lift, Run, Rest }

/** One piece of the day's time line; [weight] is its length relative to the others. */
data class DaySeg(val kind: SegKind, val weight: Float)

/** The group strip: who is on the mountain and what they are doing. [hidden] is "הסתר אותי עכשיו". */
data class GroupLine(
    val faces: List<FaceColors>,
    val onMountain: Int,
    val detail: String,
    val hidden: Boolean = false,
)

/** "היום על ההר": descents only, never a speed. */
data class TodayFigures(
    val runs: Int,
    val km: Double,
    val dropM: Int,
    val line: List<DaySeg>,
    val hours: List<String>,
)

/** "החופשה האחרונה". */
data class LastHoliday(val resort: String, val dates: String, val days: Int, val km: Int, val runs: Int) {
    /**
     * The metres on skis that [km] rounds, for a screen in miles: converting the whole kilometres would round twice.
     * Outside the constructor, so two holidays with the same figures stay equal.
     */
    var skiM: Double = km * 1000.0
}

/** Everything the home screens, "עוד" and the settings show that does not come from the phone itself. */
data class HomeData(
    val resort: String,
    val group: GroupLine?,
    val today: TodayFigures?,
    val lastHoliday: LastHoliday?,
    /** The countries whose maps are on the phone and their size, e.g. "אוסטריה · 62 MB"; null when none. */
    val maps: String?,
    val partner: Boolean = false,
)

object HomePreview {
    /** Shown only while no real resort is known (the switch "כאילו אני באתר" on a phone that was never at one): the only map the app ships today. */
    private const val RESORT = "אישגל"

    /** What is true today: nothing of the above exists yet, so every screen shows its designed empty state. */
    val empty = HomeData(resort = RESORT, group = null, today = null, lastHoliday = null, maps = null)

    // figure colours are a person's own choice (jacket, helmet, skin, lens): data one day, theme colours until then
    private val crew = listOf(
        FaceColors(Ink.PisteBlue, Ink.Text, Ink.SkinMid, Ink.Amber),
        FaceColors(Ink.PisteRed, Ink.Amber, Ink.SkinLight, Ink.Primary),
        FaceColors(Ink.FriendGreen, Ink.Chip, Ink.SkinDark, Ink.Bad),
        FaceColors(Ink.FriendViolet, Ink.FriendPink, Ink.SkinLight, Ink.Good),
    )

    private fun line(vararg w: Pair<SegKind, Int>) = w.map { DaySeg(it.first, it.second.toFloat()) }

    /** The sample day of the design canvas. */
    val designed = HomeData(
        resort = RESORT,
        group = GroupLine(crew, onMountain = 4, detail = "דנה ברכבל · יואב ונועה במסעדה"),
        today = TodayFigures(
            runs = 9, km = 31.4, dropM = 6120,
            line = line(
                SegKind.Lift to 9, SegKind.Run to 7, SegKind.Lift to 8, SegKind.Run to 10, SegKind.Rest to 6,
                SegKind.Lift to 10, SegKind.Run to 12, SegKind.Lift to 7, SegKind.Run to 6, SegKind.Rest to 22,
                SegKind.Lift to 9, SegKind.Run to 11, SegKind.Lift to 8, SegKind.Run to 9, SegKind.Lift to 6,
            ),
            hours = listOf("08:50", "11:00", "13:00"),
        ),
        lastHoliday = LastHoliday(RESORT, "15-17 בדצמבר 2026", days = 3, km = 122, runs = 41),
        maps = "אוסטריה · 62 MB",
    )
}
