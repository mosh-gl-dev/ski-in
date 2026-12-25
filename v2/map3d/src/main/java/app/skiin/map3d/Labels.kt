package app.skiin.map3d

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc

/** What a label names; decides how it is drawn. */
enum class LabelKind { VILLAGE, PEAK, FOOD, PLACE, LIFT, RUN }

/**
 * One name on the map: a point of the world, the text, and from how close it shows.
 * The 3D picture has no text; the labels are drawn in 2D over it at the projected points.
 */
class MapLabel(
    val text: String,
    val kind: LabelKind,
    val x: Double,
    val y: Double,
    val z: Double,
    /** Shown while the ground at the label is at most this many metres per pixel. */
    val maxMetresPerPixel: Double,
    /** Higher wins when two labels want the same room. */
    val priority: Int,
    /** ARGB of the marker (the grade of a run, amber for food and lifts). */
    val colour: Int,
)

/** The labels of a site document: places, lifts (at the bottom station) and run numbers (half way down). */
object Labels {
    fun of(doc: SiteDoc, ground: Ground): List<MapLabel> {
        val out = ArrayList<MapLabel>()
        // a name needs ground under it: none where the map has already dissolved into the sky
        val edge = (Map3dRules.EDGE_FADE_M / 2).toInt()
        fun onMap(x: Double, y: Double) =
            x > ground.shown[0] + edge && x < ground.shown[2] - edge && y > ground.shown[1] + edge && y < ground.shown[3] - edge
        for (p in doc.places) {
            if (!onMap(p.e.toDouble(), p.n.toDouble())) continue
            val kind = when (p.kind) {
                "village" -> LabelKind.VILLAGE
                "peak" -> LabelKind.PEAK
                "food" -> LabelKind.FOOD
                else -> LabelKind.PLACE
            }
            val major = kind == LabelKind.VILLAGE || kind == LabelKind.PEAK
            val text = p.he ?: p.name
            if (text.isBlank()) continue
            out.add(
                MapLabel(
                    text, kind, p.e.toDouble(), p.n.toDouble(), ground.heightAt(p.e.toDouble(), p.n.toDouble()) + Map3dRules.LABEL_PLACE_OVER_M,
                    if (major) Map3dRules.LABEL_MAJOR_MPP else Map3dRules.LABEL_MINOR_MPP,
                    when (kind) {
                        LabelKind.VILLAGE -> Map3dRules.LABEL_RANK_VILLAGE
                        LabelKind.PEAK -> Map3dRules.LABEL_RANK_PEAK
                        LabelKind.FOOD -> Map3dRules.LABEL_RANK_FOOD
                        else -> Map3dRules.LABEL_RANK_PLACE
                    },
                    if (kind == LabelKind.FOOD) MapColors.AMBER else MapColors.TEXT,
                ),
            )
        }
        for (l in doc.lifts) {
            val text = listOfNotNull(l.ref, l.he ?: l.name).joinToString(" ")
            if (text.isBlank()) continue
            // a document built in code may hold a lift or a run without a line; the parser never lets one through
            val line = l.lines.firstOrNull() ?: continue
            val x = line.xy[0].toDouble()
            val y = line.xy[1].toDouble()
            out.add(
                MapLabel(
                    text, LabelKind.LIFT, x, y, ground.heightAt(x, y) + Map3dRules.STATION_HEIGHT_M + Map3dRules.LABEL_PLACE_OVER_M,
                    Map3dRules.LABEL_LIFT_MPP, Map3dRules.LABEL_RANK_LIFT, if (l.open) MapColors.LIFT else MapColors.DIM,
                ),
            )
        }
        for (r in doc.runs) {
            val ref = r.ref ?: continue
            val pts = Polyline.clean(r.lines.maxByOrNull { Polyline.length(Polyline.clean(it)) } ?: continue)
            val mid = midpoint(pts) ?: continue
            out.add(
                MapLabel(
                    ref, LabelKind.RUN, mid[0], mid[1], ground.heightAt(mid[0], mid[1]) + Map3dRules.LABEL_RUN_OVER_M,
                    Map3dRules.LABEL_RUN_MPP, Map3dRules.LABEL_RANK_RUN,
                    when (r.grade) {
                        Grade.BLUE -> MapColors.PISTE_BLUE
                        Grade.RED -> MapColors.PISTE_RED
                        Grade.BLACK -> MapColors.PISTE_BLACK_CORE
                        else -> MapColors.DIM
                    },
                ),
            )
        }
        return out
    }

    /** The point half way along a polyline. */
    internal fun midpoint(p: DoubleArray): DoubleArray? {
        if (p.size < 4) return null
        var left = Polyline.length(p) / 2
        var i = 2
        while (i < p.size) {
            val d = kotlin.math.hypot(p[i] - p[i - 2], p[i + 1] - p[i - 1])
            if (d >= left && d > 0.0) {
                val t = left / d
                return doubleArrayOf(p[i - 2] + (p[i] - p[i - 2]) * t, p[i - 1] + (p[i + 1] - p[i - 1]) * t)
            }
            left -= d
            i += 2
        }
        return doubleArrayOf(p[p.size - 2], p[p.size - 1])
    }
}

/**
 * Decides which labels get room on the screen: the most important first, and none that would touch one already
 * placed. Rectangles are left, top, right, bottom in pixels.
 */
class LabelLayout {
    private var taken = FloatArray(4 * 64)
    private var count = 0

    fun reset() {
        count = 0
    }

    /** Takes the rectangle and returns true when it is free (with [gap] pixels around it). */
    fun take(left: Float, top: Float, right: Float, bottom: Float, gap: Float): Boolean {
        for (k in 0 until count) {
            val o = k * 4
            if (left - gap < taken[o + 2] && right + gap > taken[o] && top - gap < taken[o + 3] && bottom + gap > taken[o + 1]) return false
        }
        if (count * 4 == taken.size) taken = taken.copyOf(taken.size * 2)
        val o = count * 4
        taken[o] = left; taken[o + 1] = top; taken[o + 2] = right; taken[o + 3] = bottom
        count++
        return true
    }
}
