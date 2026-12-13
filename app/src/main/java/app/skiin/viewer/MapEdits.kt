package app.skiin.viewer

import app.skiin.data.MapEditEntity
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns the merged map suggestions ([Merged], see [EditConsensus]) into things the renderer can draw.
 * Everything sits on the terrain surface:
 *
 *  - areas: translucent patches with soft edges, laid exactly on the triangles of the snow mesh
 *    (their grid is the mesh grid, halved); a forest is filled with low-poly conifers, a rocky area
 *    with boulders, a mogul field with little mounds - scattered on a jittered world grid, so the same
 *    area always gives the same trees; a cliff is a step of dark, layered rock with snow on top, and a
 *    valley is the hollow in the surface itself with a thin line along its bottom;
 *  - streams and hand-drawn pistes: ribbons draped over the ground;
 *  - lifts: cables on pylons from station to station, drawn as constant-width ribbons;
 *  - buildings (house, hut, hotel, lift station, shed - and the station at each end of a drawn lift):
 *    parametric models baked by [BuildingMesh];
 *  - single objects (tree, rock, pylon): baked with the forests, or one unit mesh placed per instance;
 *  - places (restaurant, toilets, hazards ...): icon pins of constant screen size.
 *
 * Pure CPU work without GL calls; runs on the viewer's edit thread.
 */
internal object EditModel {

    const val MESH_TREE = 0
    const val MESH_ROCK = 1
    const val MESH_STATION_BOTTOM = 2
    const val MESH_STATION_MID = 3
    const val MESH_STATION_TOP = 4
    const val MESH_PYLON = 5
    const val MESH_COUNT = 6

    // ---- TRUE SCALE: the real size of everything that stands on the map, metres. A person is 1.75 m
    // (ViewerRenderer.AVATAR_M); these are sized against that and never grow with the distance.
    /** Height of a single tree (the trees of a forest are 9 to 16 m, see [scatter]). */
    const val TREE_M = 12f
    /** Width of a single boulder (about half as high). */
    const val ROCK_M = 3.5f
    /** Height of a lone lift pylon. */
    const val PYLON_M = 10f
    /** Width of a station building / hut (9 m to the ridge of its roof). */
    const val STATION_M = 12f

    /** Floats per pin: x, y, true z, icon index, scale, alpha. */
    const val PIN_FLOATS = 6
    /** A building / a single tree smaller than this on screen (dp) is drawn as a small marker instead (the same limit as "can it be seen" in the editor). */
    const val FAR_MARK_DP = 14f

    private const val MAX_TREES = 3500
    private const val MAX_ROCKS = 1400
    private const val MAX_MOGULS = 1500
    private const val MAX_PATCH_FLOATS = 1_500_000
    private const val PATCH_LIFT = 0.12f

    class Obj(val x: Float, val y: Float, val z: Float, val mesh: Int, val votes: Int, val headingDeg: Float)

    class Scene(
        /** Draped translucent triangles (flat vertices: x, y, true z, rgba). */
        val patches: FloatArray,
        val patchFloats: Int,
        /** Opaque props baked in world coordinates (boulders, moguls). */
        val solids: FloatArray,
        val solidFloats: Int,
        /** Trees, most important first: drawing a prefix of the buffer thins the forest evenly. */
        val forest: FloatArray,
        val forestFloats: Int,
        val treeVerts: Int,
        /** [RibbonBuilder] segments: lifts, outlines, selection. */
        val ribbons: FloatArray,
        val ribbonFloats: Int,
        val objects: List<Obj>,
        val pins: FloatArray,
        val pinCount: Int,
        /** The hand-drawn pistes and lifts as lines for the ambient skiers and the moving carriers. */
        val amb: AmbSource = AmbSource.EMPTY,
        /** Ground cells of [patches], [solids] and [ribbons]: the renderer draws only those in view. */
        val patchCells: CullRanges = CullRanges.NONE,
        val solidCells: CullRanges = CullRanges.NONE,
        val ribbonCells: CullRanges = CullRanges.NONE,
        /** Cells of [forest]; inside a cell the trees keep their order (most important first). */
        val forestCells: CullRanges = CullRanges.NONE,
        /** The names of the named buildings, each over its roof (biggest building first). */
        val labels: List<ResortLabelGl.Spec> = emptyList(),
    )

    val EMPTY = Scene(FloatArray(0), 0, FloatArray(0), 0, FloatArray(0), 0, 1, FloatArray(0), 0, emptyList(), FloatArray(0), 0)

    private const val MAX_NAME_LABELS = 80

    /** Side of a ground cell of the buffers (see [CullRanges]). */
    private const val CULL_CELL_M = 240f

    private val singleTree: MeshBuilder by lazy { ViewerMeshes.tree() }

    private class Prop(val x: Float, val y: Float, val z: Float, val size: Float, val rank: Float, val tint: Float)

    /** rgba of the patch of an area sub type. */
    fun areaColor(sub: String): FloatArray = when (sub) {
        AreaSub.FOREST -> floatArrayOf(0.10f, 0.36f, 0.20f, 0.34f)
        AreaSub.ROCK -> floatArrayOf(0.46f, 0.47f, 0.50f, 0.42f)
        AreaSub.CLIFF -> floatArrayOf(0.25f, 0.23f, 0.24f, 0.86f)
        AreaSub.STREAM -> floatArrayOf(0.04f, 0.33f, 0.62f, 0.90f)
        AreaSub.VALLEY -> floatArrayOf(0.30f, 0.42f, 0.62f, 0.07f)
        AreaSub.SNOW -> floatArrayOf(0.97f, 0.99f, 1.00f, 0.72f)
        AreaSub.ICE -> floatArrayOf(0.50f, 0.86f, 0.96f, 0.58f)
        AreaSub.MOGULS -> floatArrayOf(0.60f, 0.52f, 0.86f, 0.30f)
        AreaSub.POWDER -> floatArrayOf(0.78f, 0.72f, 1.00f, 0.46f)
        AreaSub.CLOSED -> floatArrayOf(0.93f, 0.16f, 0.16f, 0.38f)
        AreaSub.SLOW -> floatArrayOf(0.98f, 0.80f, 0.10f, 0.40f)
        else -> floatArrayOf(0.5f, 0.5f, 0.5f, 0.3f)
    }

    fun pisteColor(sub: String): FloatArray = when (sub) {
        "green" -> MapPalette.GREEN
        "red" -> MapPalette.RED
        "black" -> MapPalette.BLACK
        else -> MapPalette.BLUE
    }

    /** rgb of the cable of a lift type. */
    fun liftColor(sub: String): FloatArray = when (sub) {
        "gondola" -> floatArrayOf(0.93f, 0.27f, 0.22f)
        "tbar" -> floatArrayOf(0.30f, 0.78f, 0.86f)
        "carpet" -> floatArrayOf(0.98f, 0.55f, 0.12f)
        else -> floatArrayOf(1.00f, 0.74f, 0.08f)
    }

    private val SELECT = floatArrayOf(1.00f, 0.22f, 0.62f)
    private val OWN_MINE = floatArrayOf(0.36f, 0.78f, 0.98f)
    private val OWN_BOTH = floatArrayOf(1f, 1f, 1f)
    private const val MAX_OUTLINE_FLOATS = 600_000

    private fun hash(ix: Int, iy: Int, salt: Int): Float {
        var h = ix * 374761393 + iy * 668265263 + salt * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777216f
    }

    /**
     * @param rows the active records (for the selection outline)
     * @param exag vertical exaggeration of the view: props are baked so that they keep their proportions
     * @param outlines edit mode: also draw the helper outlines (extent of every height suggestion)
     */
    fun build(
        merged: Merged, rows: List<MapEditEntity>, enu: Enu, height: HeightField, fallbackZ: Float,
        selectedId: String?, outlines: Boolean, exag: Float, ownId: String? = null,
    ): Scene {
        if (merged === Merged.EMPTY) return EMPTY
        val surf = height.surface
        val ground = Ground(height, fallbackZ)
        val patches = MeshBuilder(8192)
        val solids = MeshBuilder(2048)
        val ribbons = RibbonBuilder(4096)
        val objects = ArrayList<Obj>()
        val labels = ArrayList<ResortLabelGl.Spec>()
        val pins = ArrayList<Float>()
        val trees = ArrayList<Prop>()
        val rocks = ArrayList<Prop>()
        val moguls = ArrayList<Prop>()
        val treeKeys = HashSet<Long>()
        val ambPistes = ArrayList<AmbLine>()
        val ambLifts = ArrayList<AmbLine>()
        val ex = max(1f, exag)

        // ---- areas
        val field = merged.areaField
        // (every record on its own: one that cannot be drawn is skipped, the rest of the map stays)
        for (i in merged.areas.indices) {
            val a = merged.areas[i]
            try {
                val c = areaColor(a.sub)
                val shape = a.shape
                if (a.sub == AreaSub.STREAM && !shape.isPolygon) {
                    // dark water with a light streak down the middle: reads on snow and on a blue piste alike
                    val line = smooth(shape.pts, shape.n)
                    val half = max(2f, shape.radius)
                    drapeRibbon(patches, ground, line, line.size / 2, half, c[0], c[1], c[2], c[3], 4, 0.45f, 0.25f)
                    drapeRibbon(patches, ground, line, line.size / 2, half * 0.42f, 0.62f, 0.88f, 1.00f, 0.85f, 2, 0.55f, 0.6f)
                } else if (a.sub == AreaSub.CLIFF) {
                    // the rock itself: a step of dark, layered rock with snow on top
                    if (surf != null && solids.size < MAX_PATCH_FLOATS) cliffRock(solids, surf, field, i, shape, ex)
                } else if (a.sub == AreaSub.VALLEY) {
                    // The hollow itself is in the snow surface. What makes it read as a valley and not as
                    // a grey stain: the cool blue of snow in shade, deepest along the bottom, a thin line
                    // down the valley floor and a hairline along each rim.
                    if (!shape.isPolygon && shape.n >= 2) {
                        val line = smooth(shape.pts, shape.n)
                        val half = max(HeightSource.MIN_STROKE_HALF_M, shape.radius)
                        drapeRibbon(patches, ground, line, line.size / 2, half, 0.42f, 0.60f, 0.95f, 0.34f, 6, 0.30f, 1f, 0f, half * 1.5f)
                        drapeRibbon(patches, ground, line, line.size / 2, 1.4f, 0.30f, 0.46f, 0.78f, 0.60f, 2, 0.35f, 0.5f, 0f, half)
                        drapeEdge(ribbons, ground, line, line.size / 2, half * 0.92f, 0.60f, 0.68f, 0.82f, half * 0.8f)
                    } else if (surf != null && patches.size < MAX_PATCH_FLOATS) {
                        areaPatch(patches, surf, field, i, shape, false, floatArrayOf(0.42f, 0.60f, 0.95f, 0.26f))
                        outline(ribbons, ground, shape, 0.32f, 0.60f, 0.68f, 0.82f)
                    }
                } else if (surf != null && patches.size < MAX_PATCH_FLOATS) {
                    areaPatch(patches, surf, field, i, shape, false, c)
                }
                when (a.sub) {
                    AreaSub.FOREST -> scatter(trees, treeKeys, field, i, shape, ground, 13f, 1800, 9f, 16f, 11)
                    AreaSub.ROCK -> scatter(rocks, null, field, i, shape, ground, 10f, 500, 2.5f, 6.5f, 23)
                    AreaSub.MOGULS -> scatter(moguls, null, field, i, shape, ground, 6.5f, 900, 3.2f, 4.6f, 53)
                }
                if (a.sub == AreaSub.CLOSED) outline(ribbons, ground, shape, 0.9f, 0.93f, 0.16f, 0.16f)
            } catch (t: Throwable) {
                EditConsensus.badRecord(a.id, t)
            }
        }

        // ---- hand-drawn pistes
        for (p in merged.pistes) {
            try {
                val line = smooth(p.pts, p.pts.size / 2)
                val c = pisteColor(p.sub)
                // like the recorded runs: groomed snow with a pale wash of the colour and a fine line in
                // the full colour along each side (see MapPalette). Strips of about three metres across
                // follow the ground closely enough not to cut into the slope.
                val half = max(4f, p.halfWidth)
                val across = (ceil(half * 2f / 3f).toInt() + 2).coerceIn(4, 18)
                if (patches.size < MAX_PATCH_FLOATS) {
                    drapeRibbon(patches, ground, line, line.size / 2, half, c[0], c[1], c[2], MapPalette.PISTE_WASH + 0.05f, across, 0.35f, 0.1f, 0.5f)
                    drapeEdge(ribbons, ground, line, line.size / 2, half, c[0], c[1], c[2])
                }
                ambPiste(ambPistes, ground, line, half, p.sub)
            } catch (t: Throwable) {
                EditConsensus.badRecord(p.ids.firstOrNull() ?: "", t)
            }
        }

        // ---- lifts
        for (l in merged.lifts) {
            try {
                liftGeometry(ribbons, patches, solids, ex, ground, l, ambLifts)
            } catch (t: Throwable) {
                EditConsensus.badRecord(l.ids.firstOrNull() ?: "", t)
            }
        }

        // ---- single objects and places
        for (p in merged.points) {
            val z = ground.z(p.x, p.y)
            if (z.isNaN() || p.x.isNaN() || p.y.isNaN()) continue
            // (a tree that several people marked is a slightly bigger tree, not a giant)
            val votes = 1f + 0.06f * min(4, p.support - 1)
            when (p.kind) {
                // single trees and rocks are baked with the forests and boulders (one draw call for all
                // of them, however many there are); first in line, so they are never thinned out
                EditKind.TREE -> {
                    val size = if (p.sizeM > 0f) p.sizeM else TREE_M * votes
                    // (a tree somebody placed by hand is looked at from close by: the detailed model, with snow)
                    if (solids.size < MAX_PATCH_FLOATS) bakeTo(solids, singleTree, Prop(p.x, p.y, z, size, -1f, 1f), ex, 0.9f)
                    else trees.add(Prop(p.x, p.y, z, size, -1f, 1f))
                    // true size is a pixel or two with the mountain in view: a green dot stands in for it there
                    farMark(pins, p.x, p.y, z, PinGl.CELL_TREE, 0.36f, size)
                }
                EditKind.ROCK -> rocks.add(Prop(p.x, p.y, z, if (p.sizeM > 0f) p.sizeM else ROCK_M * votes, -1f, 1f))
                EditKind.PYLON -> objects.add(Obj(p.x, p.y, z, MESH_PYLON, p.support, 0f))
                // buildings are baked like the boulders: any number of them is one draw call
                EditKind.BUILDING -> try {
                    if (solids.size < MAX_PATCH_FLOATS) {
                        val spec = BuildingSpec.of(p.spec, EditMeta(sub = p.sub, name = p.name))
                        BuildingMesh.bake(solids, spec, p.x, p.y, { gx, gy -> ground.z(gx, gy) }, ex)
                        // too small to see from afar: a little badge of its type takes its place (named or not)
                        farMark(pins, p.x, p.y, z, PinGl.CELL_BUILDING + max(0, BuildingType.ALL.indexOf(spec.type)), 0.62f, max(spec.widthM, spec.lengthM))
                        // its name floats over the roof (shown from the medium zoom on, like the lift names)
                        if (spec.name.isNotBlank() && labels.size < MAX_NAME_LABELS) {
                            labels.add(ResortLabelGl.Spec(spec.name, ResortScene.KIND_LIFT, p.x, p.y, z + (spec.heightM + 3.5f) / ex, -spec.widthM * spec.lengthM))
                        }
                    }
                } catch (t: Throwable) {
                    EditConsensus.badRecord(p.ids.firstOrNull() ?: "", t)
                }
                // (an old "station" record: the same little station building as at the ends of a lift)
                EditKind.STATION -> if (solids.size < MAX_PATCH_FLOATS) {
                    BuildingMesh.bake(solids, BuildingSpec.liftStation(p.sub, 180f), p.x, p.y, { gx, gy -> ground.z(gx, gy) }, ex)
                }
                else -> {
                    pins.add(p.x); pins.add(p.y); pins.add(z)
                    pins.add(EditCatalog.pinIndex(p.kind, p.sub).toFloat())
                    pins.add(1f + 0.10f * min(3, p.support - 1))
                    pins.add(1f)
                }
            }
        }

        // ---- helper outlines (edit mode) and the selection
        if (outlines && ownId != null) {
            // "what can I change here?": an ice-blue ring at the foot of every single object of mine and an
            // ice-blue hairline around every area of mine (white where somebody else said the same).
            // What the others drew stays unmarked - a tap on it shows whose it is and how many agree.
            val owner = HashMap<String, Boolean>(rows.size * 2)
            for (r in rows) owner[r.editId] = r.deviceId == ownId
            val limit = ribbons.size + MAX_OUTLINE_FLOATS
            // (single objects carry no mark of their own: with dozens of trees the rings were clutter, and a
            // tap tells whose a thing is. The selected one gets its ring further down.)
            for (a in merged.areas) {
                if (owner[a.id] != true || a.sub == AreaSub.CLOSED || a.id == selectedId || ribbons.size > limit) continue
                try {
                    outline(ribbons, ground, a.shape, 0.5f, OWN_MINE[0], OWN_MINE[1], OWN_MINE[2])
                } catch (t: Throwable) {
                    EditConsensus.badRecord(a.id, t)
                }
            }
        }
        if (outlines) {
            for (s in merged.heights.sources) {
                if (s.shape != null || s.id == selectedId) continue
                if (s.h >= 0f) ring(ribbons, ground, s.x, s.y, s.r, 0.6f, 0.95f, 0.50f, 0.10f)
                else ring(ribbons, ground, s.x, s.y, s.r, 0.6f, 0.15f, 0.50f, 0.95f)
            }
        }
        if (selectedId != null) {
            val e = rows.firstOrNull { it.editId == selectedId }
            try {
                if (e != null) selection(ribbons, ground, enu, e)
            } catch (t: Throwable) {
                EditConsensus.badRecord(selectedId, t)
            }
        }

        // ---- bake the scattered props
        val treeTpl = ViewerMeshes.forestTree()
        val treeVerts = treeTpl.size / 7
        trees.sortBy { it.rank }
        val nTrees = min(trees.size, MAX_TREES)
        val forest = FloatArray(nTrees * treeTpl.size)
        var fo = 0
        for (k in 0 until nTrees) fo = bake(forest, fo, treeTpl, trees[k], ex, 0.9f)

        rocks.sortBy { it.rank }
        val rockTpl = ViewerMeshes.rock()
        for (k in 0 until min(rocks.size, MAX_ROCKS)) bakeTo(solids, rockTpl, rocks[k], ex, 1f)
        moguls.sortBy { it.rank }
        val mogulTpl = ViewerMeshes.mogul()
        for (k in 0 until min(moguls.size, MAX_MOGULS)) bakeTo(solids, mogulTpl, moguls[k], ex, 1f)

        val pinArr = FloatArray(pins.size)
        for (k in pins.indices) pinArr[k] = pins[k]
        // ordered by ground cell, so that a frame only draws what can be on screen
        val (pData, pCells) = CullRanges.sort(patches.data, patches.size, 7, 3, CULL_CELL_M)
        val (sData, sCells) = CullRanges.sort(solids.data, solids.size, 7, 3, CULL_CELL_M)
        val (rData, rCells) = CullRanges.sort(ribbons.data, ribbons.size, RibbonBuilder.STRIDE, 6, CULL_CELL_M)
        // (a whole tree is one "primitive": the cell of its first vertex takes all of it)
        val (fData, fCells) = CullRanges.sort(forest, fo, 7, max(1, treeVerts), CULL_CELL_M)
        return Scene(
            pData, pData.size, sData, sData.size, fData, fData.size, max(1, treeVerts),
            rData, rData.size, objects, pinArr, pinArr.size / PIN_FLOATS,
            if (ambPistes.isEmpty() && ambLifts.isEmpty()) AmbSource.EMPTY else AmbSource(ambPistes, ambLifts),
            pCells, sCells, rCells, fCells,
            labels.sortedBy { it.priority },
        )
    }

    /**
     * A marker of constant size on screen that shows only while the thing itself ([sizeM] across) is
     * smaller than [FAR_MARK_DP] on screen: the last float of a pin above 1.5 is "world size", see [PinGl].
     */
    private fun farMark(pins: ArrayList<Float>, x: Float, y: Float, z: Float, cell: Int, scale: Float, sizeM: Float) {
        pins.add(x); pins.add(y); pins.add(z)
        pins.add(cell.toFloat())
        pins.add(scale)
        pins.add(max(2f, sizeM))
    }

    /** What is being drawn right now (not saved yet): a brush stroke, the corners of a polygon, a lift line. */
    class Draft(val tris: FloatArray, val triFloats: Int, val ribbons: FloatArray, val ribbonFloats: Int)

    val NO_DRAFT = Draft(FloatArray(0), 0, FloatArray(0), 0)

    /**
     * @param pts x, y pairs in the frame; [n] points
     * @param brush > 0: a stroke of that radius; 0: corner points joined by lines ([closed] = polygon)
     */
    fun draft(height: HeightField, fallbackZ: Float, pts: FloatArray, n: Int, brush: Float, closed: Boolean, rgb: FloatArray): Draft {
        if (n == 0) return NO_DRAFT
        val ground = Ground(height, fallbackZ)
        val tris = MeshBuilder(4096)
        val rb = RibbonBuilder(2048)
        if (brush > 0f) {
            val line = if (n >= 3) smooth(pts, n) else pts.copyOf(n * 2)
            if (n == 1) {
                disc(tris, ground, pts[0], pts[1], brush, rgb[0], rgb[1], rgb[2], 0.55f)
            } else {
                drapeRibbon(tris, ground, line, line.size / 2, brush, rgb[0], rgb[1], rgb[2], 0.55f, 4, 0.35f, 0.35f)
            }
        } else {
            for (i in 0 until n) {
                ring(rb, ground, pts[i * 2], pts[i * 2 + 1], 5f, 1.1f, rgb[0], rgb[1], rgb[2], 10)
                if (i + 1 < n) groundLine(rb, ground, pts[i * 2], pts[i * 2 + 1], pts[i * 2 + 2], pts[i * 2 + 3], 1.0f, rgb[0], rgb[1], rgb[2])
            }
            if (closed && n >= 3) {
                groundLine(rb, ground, pts[n * 2 - 2], pts[n * 2 - 1], pts[0], pts[1], 0.6f, rgb[0], rgb[1], rgb[2])
            }
        }
        return Draft(tris.data, tris.size, rb.data, rb.size)
    }

    // ------------------------------------------------------------------ ground

    internal class Ground(private val height: HeightField, private val fallbackZ: Float) {
        fun z(x: Float, y: Float): Float {
            var g = height.ground(x, y, 0)
            if (g.isNaN()) g = height.nearest(x, y)
            return if (g.isNaN()) fallbackZ else g
        }
    }

    // ------------------------------------------------------------------ areas

    /**
     * The patch of one area on the grid of the snow mesh, halved: every patch triangle lies inside one
     * triangle of the mesh (same diagonal), so a polygon offset is all it takes to draw it without
     * z-fighting. The alpha of each node is the soft mask of the shape, zero where another description
     * of the spot has the majority.
     */
    private fun areaPatch(b: MeshBuilder, surf: TerrainSurface, field: AreaField?, index: Int, shape: Shape, cliff: Boolean, c: FloatArray) {
        var step = surf.cell / 2f
        val bx = surf.x0 + surf.cell / 2f
        val by = surf.y0 + surf.cell / 2f
        var div = 2
        while (((shape.maxX - shape.minX) / step + 3f) * ((shape.maxY - shape.minY) / step + 3f) > 60_000f && div > 1) {
            step *= 2f
            div /= 2
        }
        val k0 = floor((shape.minX - bx) / step).toInt()
        val k1 = ceil((shape.maxX - bx) / step).toInt()
        val l0 = floor((shape.minY - by) / step).toInt()
        val l1 = ceil((shape.maxY - by) / step).toInt()
        val w = k1 - k0 + 1
        val h = l1 - l0 + 1
        if (w < 2 || h < 2 || w.toLong() * h > 250_000L) return
        val alpha = FloatArray(w * h)
        val zs = FloatArray(w * h)
        val feather = max(shape.feather(), step * 1.2f)
        for (l in 0 until h) {
            val y = by + (l0 + l) * step
            for (k in 0 until w) {
                val x = bx + (k0 + k) * step
                val o = l * w + k
                var a = shape.mask(x, y, feather)
                if (a > 0f && field != null && !field.wins(index, x, y)) a = 0f
                alpha[o] = a
                zs[o] = if (a > 0f) surf.sample(x, y) else Float.NaN
            }
        }
        for (l in 0 until h - 1) {
            for (k in 0 until w - 1) {
                val o = l * w + k
                val a00 = alpha[o]; val a10 = alpha[o + 1]; val a01 = alpha[o + w]; val a11 = alpha[o + w + 1]
                if (a00 <= 0f && a10 <= 0f && a01 <= 0f && a11 <= 0f) continue
                val x0 = bx + (k0 + k) * step
                val y0 = by + (l0 + l) * step
                var z00 = zs[o]; var z10 = zs[o + 1]; var z01 = zs[o + w]; var z11 = zs[o + w + 1]
                if (z00.isNaN()) z00 = surf.sample(x0, y0)
                if (z10.isNaN()) z10 = surf.sample(x0 + step, y0)
                if (z01.isNaN()) z01 = surf.sample(x0, y0 + step)
                if (z11.isNaN()) z11 = surf.sample(x0 + step, y0 + step)
                if (z00.isNaN() || z10.isNaN() || z01.isNaN() || z11.isNaN()) continue
                if (b.size > MAX_PATCH_FLOATS) return
                // a cliff is not one flat colour: darker and lighter streaks of rock
                val t = if (cliff) 0.72f + 0.5f * hash(k0 + k, (l0 + l) / 3, 7) else 1f
                val r = c[0] * t; val g = c[1] * t; val bl = c[2] * t
                val ca = c[3]
                b.v(x0, y0, z00 + PATCH_LIFT, r, g, bl, a00 * ca)
                b.v(x0 + step, y0, z10 + PATCH_LIFT, r, g, bl, a10 * ca)
                b.v(x0 + step, y0 + step, z11 + PATCH_LIFT, r, g, bl, a11 * ca)
                b.v(x0, y0, z00 + PATCH_LIFT, r, g, bl, a00 * ca)
                b.v(x0 + step, y0 + step, z11 + PATCH_LIFT, r, g, bl, a11 * ca)
                b.v(x0, y0 + step, z01 + PATCH_LIFT, r, g, bl, a01 * ca)
            }
        }
    }

    /**
     * A cliff as rock, not as a stain: inside the area the ground is raised to a shelf - level with the
     * upper part of the area, at least [CLIFF_MIN_M] and at most [CLIFF_MAX_M] above the snow - that
     * breaks off at the edge of the area in a wall. The walls are dark rock in layers (strata by
     * altitude, lit like the terrain), flat tops carry snow. Built on the halved grid of the snow mesh,
     * opaque, in true altitudes (so the vertical exaggeration of the view stretches it like the mountain).
     */
    private fun cliffRock(b: MeshBuilder, surf: TerrainSurface, field: AreaField?, index: Int, shape: Shape, exag: Float) {
        var step = surf.cell / 2f
        val bx = surf.x0 + surf.cell / 2f
        val by = surf.y0 + surf.cell / 2f
        while (((shape.maxX - shape.minX) / step + 5f) * ((shape.maxY - shape.minY) / step + 5f) > 40_000f) step *= 2f
        val k0 = floor((shape.minX - bx) / step).toInt() - 1
        val k1 = ceil((shape.maxX - bx) / step).toInt() + 1
        val l0 = floor((shape.minY - by) / step).toInt() - 1
        val l1 = ceil((shape.maxY - by) / step).toInt() + 1
        val w = k1 - k0 + 1
        val h = l1 - l0 + 1
        if (w < 3 || h < 3) return
        val zs = FloatArray(w * h)
        val inside = BooleanArray(w * h)
        val heights = ArrayList<Float>()
        for (l in 0 until h) {
            val y = by + (l0 + l) * step
            for (k in 0 until w) {
                val x = bx + (k0 + k) * step
                val o = l * w + k
                val z = surf.sample(x, y)
                zs[o] = z
                if (!z.isNaN() && shape.contains(x, y) && (field == null || field.wins(index, x, y))) {
                    inside[o] = true
                    heights.add(z)
                }
            }
        }
        if (heights.size < 1) return
        heights.sort()
        // the shelf is level with the upper part of the area
        val zRef = heights[min(heights.size - 1, (heights.size * 0.8f).toInt())]
        val small = min(shape.maxX - shape.minX, shape.maxY - shape.minY)
        val hMax = (small * 0.30f).coerceIn(CLIFF_MIN_M + 2f, CLIFF_MAX_M)
        val top = FloatArray(w * h)
        for (o in 0 until w * h) {
            val z = zs[o]
            if (z.isNaN()) {
                top[o] = Float.NaN
            } else if (!inside[o]) {
                top[o] = z + 0.1f
            } else {
                val k = o % w + k0
                val l = o / w + l0
                // a ragged crest, a little different at every node
                val jag = 0.78f + 0.44f * hash(k, l, 91)
                top[o] = z + max(CLIFF_MIN_M * jag, min(zRef - z, hMax) + CLIFF_MIN_M * (jag - 0.78f))
            }
        }
        for (l in 0 until h - 1) {
            for (k in 0 until w - 1) {
                val o = l * w + k
                if (!inside[o] && !inside[o + 1] && !inside[o + w] && !inside[o + w + 1]) continue
                val za = top[o]; val zb = top[o + 1]; val zc = top[o + w]; val zd = top[o + w + 1]
                if (za.isNaN() || zb.isNaN() || zc.isNaN() || zd.isNaN()) continue
                if (b.size > MAX_PATCH_FLOATS) return
                val x0 = bx + (k0 + k) * step
                val y0 = by + (l0 + l) * step
                rockTri(b, x0, y0, za, x0 + step, y0, zb, x0 + step, y0 + step, zd, exag, k0 + k, l0 + l)
                rockTri(b, x0, y0, za, x0 + step, y0 + step, zd, x0, y0 + step, zc, exag, k0 + k + 7, l0 + l + 3)
            }
        }
    }

    /** One facet of a cliff: snow where it is flat, layered dark rock where it is steep. */
    private fun rockTri(
        b: MeshBuilder, ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float,
        exag: Float, hx: Int, hy: Int,
    ) {
        val ux = bx - ax; val uy = by - ay; val uz = (bz - az) * exag
        val vx = cx - ax; val vy = cy - ay; val vz = (cz - az) * exag
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-9f) return
        nx /= len; ny /= len; nz /= len
        if (nz < 0f) {
            nx = -nx; ny = -ny; nz = -nz
        }
        val lam = max(0f, nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z)
        val flat = ((nz - 0.80f) / 0.15f).coerceIn(0f, 1f)
        // layers of rock by altitude, a little different from facet to facet
        val zm = (az + bz + cz) / 3f
        val layer = hash(floor(zm / 2.4f).toInt(), 0, 71)
        val rock = (0.30f + 0.16f * layer + 0.07f * hash(hx, hy, 5)) * (0.55f + 0.62f * lam)
        val snow = 0.60f + 0.42f * lam
        val r = rock * 1.02f * (1f - flat) + snow * 0.93f * flat
        val g = rock * 0.98f * (1f - flat) + snow * 0.96f * flat
        val bl = rock * 1.00f * (1f - flat) + snow * 1.00f * flat
        b.v(ax, ay, az, min(1f, r), min(1f, g), min(1f, bl), 1f)
        b.v(bx, by, bz, min(1f, r), min(1f, g), min(1f, bl), 1f)
        b.v(cx, cy, cz, min(1f, r), min(1f, g), min(1f, bl), 1f)
    }

    private const val CLIFF_MIN_M = 5f
    private const val CLIFF_MAX_M = 18f

    // the sun of the terrain (see ViewerRenderer.terrainLight)
    private const val LIGHT_X = -0.551f
    private const val LIGHT_Y = -0.401f
    private const val LIGHT_Z = 0.732f

    /**
     * Props inside an area on a jittered grid anchored to the world (deterministic: the same area gives
     * the same trees on every phone). [keys] (optional) drops props that another area already placed.
     */
    private fun scatter(
        out: ArrayList<Prop>, keys: HashSet<Long>?, field: AreaField, index: Int, shape: Shape, ground: Ground,
        spacing: Float, cap: Int, sizeLo: Float, sizeHi: Float, salt: Int,
    ) {
        // the grid is made coarse enough that even a shape filling its whole box stays under the cap:
        // a big forest gets fewer trees per hectare, evenly, instead of trees only in its southern part
        var s = spacing
        val area = (shape.maxX - shape.minX) * (shape.maxY - shape.minY)
        if (area / (s * s) > cap) s = sqrt(area / cap)
        val feather = shape.feather()
        val gx0 = floor(shape.minX / s).toInt()
        val gx1 = floor(shape.maxX / s).toInt()
        val gy0 = floor(shape.minY / s).toInt()
        val gy1 = floor(shape.maxY / s).toInt()
        var added = 0
        for (gy in gy0..gy1) {
            for (gx in gx0..gx1) {
                val x = (gx + 0.15f + 0.7f * hash(gx, gy, salt)) * s
                val y = (gy + 0.15f + 0.7f * hash(gx, gy, salt + 1)) * s
                val m = shape.mask(x, y, feather)
                if (m < 0.3f || !field.wins(index, x, y)) continue
                if (keys != null) {
                    val key = (gx.toLong() shl 36) xor (gy.toLong() shl 8) xor (s * 4f).toLong()
                    if (!keys.add(key)) continue
                }
                val size = (sizeLo + (sizeHi - sizeLo) * hash(gx, gy, salt + 2)) * (0.75f + 0.25f * m)
                out.add(Prop(x, y, ground.z(x, y), size, hash(gx, gy, salt + 3), 0.82f + 0.36f * hash(gx, gy, salt + 4)))
                // (only a guard against a degenerate grid; the spacing above already keeps the count under the cap)
                if (++added >= cap * 2) return
            }
        }
    }

    private fun bake(out: FloatArray, at: Int, tpl: MeshBuilder, p: Prop, exag: Float, widthK: Float): Int {
        var o = at
        val d = tpl.data
        var i = 0
        val n = tpl.size
        val zk = p.size / exag
        val wk = p.size * widthK
        while (i < n) {
            out[o++] = p.x + d[i] * wk
            out[o++] = p.y + d[i + 1] * wk
            out[o++] = p.z + d[i + 2] * zk
            out[o++] = min(1f, d[i + 3] * p.tint)
            out[o++] = min(1f, d[i + 4] * p.tint)
            out[o++] = min(1f, d[i + 5] * p.tint)
            out[o++] = 1f
            i += 7
        }
        return o
    }

    private fun bakeTo(b: MeshBuilder, tpl: MeshBuilder, p: Prop, exag: Float, widthK: Float) {
        val d = tpl.data
        var i = 0
        val n = tpl.size
        val zk = p.size / exag
        val wk = p.size * widthK
        while (i < n) {
            b.v(
                p.x + d[i] * wk, p.y + d[i + 1] * wk, p.z + d[i + 2] * zk - 0.15f,
                min(1f, d[i + 3] * p.tint), min(1f, d[i + 4] * p.tint), min(1f, d[i + 5] * p.tint), 1f,
            )
            i += 7
        }
    }

    // ------------------------------------------------------------------ ribbons on the ground

    /** Chaikin corner cutting (twice): a hand-drawn line without kinks. Ends stay where they are. */
    fun smooth(pts: FloatArray, n: Int): FloatArray {
        if (n < 3) return pts.copyOf(n * 2)
        var cur = pts
        var cn = n
        for (pass in 0 until 2) {
            if (cn > 600) break
            val out = FloatArray((cn * 2) * 2)
            var m = 0
            out[m++] = cur[0]; out[m++] = cur[1]
            for (i in 0 until cn - 1) {
                val ax = cur[i * 2]; val ay = cur[i * 2 + 1]
                val bx = cur[i * 2 + 2]; val by = cur[i * 2 + 3]
                out[m++] = ax * 0.75f + bx * 0.25f; out[m++] = ay * 0.75f + by * 0.25f
                out[m++] = ax * 0.25f + bx * 0.75f; out[m++] = ay * 0.25f + by * 0.75f
            }
            out[m++] = cur[cn * 2 - 2]; out[m++] = cur[cn * 2 - 1]
            cur = out.copyOf(m)
            cn = m / 2
        }
        return cur
    }

    /** Resamples a polyline every [step] metres (at least two points). */
    private fun resample(pts: FloatArray, n: Int, step: Float): FloatArray {
        var len = 0f
        for (i in 1 until n) len += hypot(pts[i * 2] - pts[i * 2 - 2], pts[i * 2 + 1] - pts[i * 2 - 1])
        if (n < 2 || len < 0.01f) return pts.copyOf(min(n, 1) * 2)
        val m = max(2, min(3000, (len / step).toInt() + 1))
        val out = FloatArray(m * 2)
        var seg = 1
        var acc = 0f
        var segLen = hypot(pts[2] - pts[0], pts[3] - pts[1])
        for (k in 0 until m) {
            val target = len * k / (m - 1)
            while (seg < n - 1 && acc + segLen < target) {
                acc += segLen
                seg++
                segLen = hypot(pts[seg * 2] - pts[seg * 2 - 2], pts[seg * 2 + 1] - pts[seg * 2 - 1])
            }
            val t = if (segLen > 1e-3f) ((target - acc) / segLen).coerceIn(0f, 1f) else 0f
            out[k * 2] = pts[seg * 2 - 2] + (pts[seg * 2] - pts[seg * 2 - 2]) * t
            out[k * 2 + 1] = pts[seg * 2 - 1] + (pts[seg * 2 + 1] - pts[seg * 2 - 1]) * t
        }
        return out
    }

    /**
     * A band of [half] metres to each side of the polyline, following the ground, [across] strips wide;
     * the outermost [soft] part of the width fades to transparent.
     */
    private fun drapeRibbon(
        b: MeshBuilder, ground: Ground, pts: FloatArray, n: Int, half: Float,
        r: Float, g: Float, bl: Float, a: Float, across: Int, lift: Float, soft: Float, edgeM: Float = 0f,
        fadeEndsM: Float = 0f,
    ) {
        if (n < 2) {
            if (n == 1) disc(b, ground, pts[0], pts[1], half, r, g, bl, a)
            return
        }
        val line = resample(pts, n, (half * 0.6f).coerceIn(2f, 4f))
        val m = line.size / 2
        if (m < 2) return
        val cols = across + 1
        val px = FloatArray(m * cols)
        val py = FloatArray(m * cols)
        val pz = FloatArray(m * cols)
        val pa = FloatArray(cols)
        // position of every column across the band, -1 .. 1
        val cu = FloatArray(cols)
        if (edgeM > 0f && across >= 4) {
            // a clean edge: full colour up to [edgeM] metres from the side, one narrow strip to fade out
            val e = (edgeM / half).coerceAtMost(0.4f)
            for (j in 1 until cols - 1) {
                cu[j] = -(1f - e) + 2f * (1f - e) * (j - 1) / (across - 2)
                pa[j] = a
            }
            cu[0] = -1f; cu[cols - 1] = 1f
        } else {
            for (j in 0 until cols) {
                cu[j] = j.toFloat() / across * 2f - 1f
                val u = abs(cu[j]) // 0 centre .. 1 edge
                pa[j] = a * ((1f - u) / max(0.05f, soft)).coerceIn(0f, 1f)
            }
        }
        for (k in 0 until m) {
            val i0 = max(0, k - 1)
            val i1 = min(m - 1, k + 1)
            val dx = line[i1 * 2] - line[i0 * 2]
            val dy = line[i1 * 2 + 1] - line[i0 * 2 + 1]
            val l = max(1e-3f, hypot(dx, dy))
            val sx = dy / l
            val sy = -dx / l
            for (j in 0 until cols) {
                val off = half * cu[j]
                val x = line[k * 2] + sx * off
                val y = line[k * 2 + 1] + sy * off
                px[k * cols + j] = x
                py[k * cols + j] = y
                pz[k * cols + j] = ground.z(x, y) + lift
            }
        }
        // (optionally the band dissolves towards both of its ends instead of being cut off square)
        var total = 0f
        val along = FloatArray(m)
        for (k in 1 until m) {
            total += hypot(line[k * 2] - line[k * 2 - 2], line[k * 2 + 1] - line[k * 2 - 1])
            along[k] = total
        }
        val ka = FloatArray(m)
        for (k in 0 until m) {
            ka[k] = if (fadeEndsM > 0f) (min(along[k], total - along[k]) / fadeEndsM).coerceIn(0f, 1f) else 1f
        }
        for (k in 0 until m - 1) {
            val f0 = ka[k]
            val f1 = ka[k + 1]
            for (j in 0 until across) {
                val o00 = k * cols + j
                val o01 = o00 + 1
                val o10 = o00 + cols
                val o11 = o10 + 1
                b.v(px[o00], py[o00], pz[o00], r, g, bl, pa[j] * f0)
                b.v(px[o01], py[o01], pz[o01], r, g, bl, pa[j + 1] * f0)
                b.v(px[o11], py[o11], pz[o11], r, g, bl, pa[j + 1] * f1)
                b.v(px[o00], py[o00], pz[o00], r, g, bl, pa[j] * f0)
                b.v(px[o11], py[o11], pz[o11], r, g, bl, pa[j + 1] * f1)
                b.v(px[o10], py[o10], pz[o10], r, g, bl, pa[j] * f1)
            }
        }
    }

    /** A thin line along both sides of a band of [half] metres around the polyline. */
    private fun drapeEdge(
        rb: RibbonBuilder, ground: Ground, pts: FloatArray, n: Int, half: Float, r: Float, g: Float, bl: Float, trimM: Float = 0f,
    ) {
        if (n < 2) return
        val line = resample(pts, n, (half * 0.6f).coerceIn(3f, 6f))
        val m = line.size / 2
        if (m < 2) return
        // [trimM]: the lines stop that far short of both ends of the band
        var total = 0f
        val along = FloatArray(m)
        for (k in 1 until m) {
            total += hypot(line[k * 2] - line[k * 2 - 2], line[k * 2 + 1] - line[k * 2 - 1])
            along[k] = total
        }
        for (side in 0 until 2) {
            val o = if (side == 0) half else -half
            var px = 0f; var py = 0f; var pz = 0f
            for (k in 0 until m) {
                val i0 = max(0, k - 1)
                val i1 = min(m - 1, k + 1)
                val dx = line[i1 * 2] - line[i0 * 2]
                val dy = line[i1 * 2 + 1] - line[i0 * 2 + 1]
                val l = max(1e-3f, hypot(dx, dy))
                val x = line[k * 2] + dy / l * o
                val y = line[k * 2 + 1] - dx / l * o
                val z = ground.z(x, y) + 0.5f
                val inside = along[k] >= trimM && total - along[k] >= trimM
                if (k > 0 && inside && along[k - 1] >= trimM) rb.seg(px, py, pz, x, y, z, 0.32f, r, g, bl)
                px = x; py = y; pz = z
            }
        }
    }

    private fun disc(b: MeshBuilder, ground: Ground, x: Float, y: Float, radius: Float, r: Float, g: Float, bl: Float, a: Float) {
        val n = 20
        val zc = ground.z(x, y) + 0.3f
        for (i in 0 until n) {
            val a0 = (2.0 * Math.PI * i / n).toFloat()
            val a1 = (2.0 * Math.PI * (i + 1) / n).toFloat()
            val x0 = x + cos(a0) * radius; val y0 = y + sin(a0) * radius
            val x1 = x + cos(a1) * radius; val y1 = y + sin(a1) * radius
            b.v(x, y, zc, r, g, bl, a)
            b.v(x0, y0, ground.z(x0, y0) + 0.3f, r, g, bl, a * 0.25f)
            b.v(x1, y1, ground.z(x1, y1) + 0.3f, r, g, bl, a * 0.25f)
        }
    }

    /** A line on the ground, cut into pieces short enough to follow it. */
    private fun groundLine(rb: RibbonBuilder, ground: Ground, x0: Float, y0: Float, x1: Float, y1: Float, width: Float, r: Float, g: Float, bl: Float) {
        val len = hypot(x1 - x0, y1 - y0)
        val steps = max(1, min(200, (len / 12f).toInt()))
        var px = x0
        var py = y0
        var pz = ground.z(px, py) + 1.2f
        for (s in 1..steps) {
            val t = s.toFloat() / steps
            val x = x0 + (x1 - x0) * t
            val y = y0 + (y1 - y0) * t
            val z = ground.z(x, y) + 1.2f
            rb.seg(px, py, pz, x, y, z, width, r, g, bl)
            px = x; py = y; pz = z
        }
    }

    private fun ring(rb: RibbonBuilder, ground: Ground, x: Float, y: Float, radius: Float, width: Float, r: Float, g: Float, bl: Float, segs: Int = 0) {
        val n = if (segs > 0) segs else (radius * 0.5f).toInt().coerceIn(16, 72)
        var px = x + radius
        var py = y
        var pz = ground.z(px, py) + 1.2f
        for (i in 1..n) {
            val a = (2.0 * Math.PI * i / n).toFloat()
            val qx = x + cos(a) * radius
            val qy = y + sin(a) * radius
            val qz = ground.z(qx, qy) + 1.2f
            rb.seg(px, py, pz, qx, qy, qz, width, r, g, bl)
            px = qx; py = qy; pz = qz
        }
    }

    private fun outline(rb: RibbonBuilder, ground: Ground, shape: Shape, width: Float, r: Float, g: Float, bl: Float) {
        val p = shape.pts
        val n = shape.n
        if (shape.isPolygon) {
            for (i in 0 until n) {
                val j = (i + 1) % n
                groundLine(rb, ground, p[i * 2], p[i * 2 + 1], p[j * 2], p[j * 2 + 1], width, r, g, bl)
            }
        } else if (n == 1) {
            ring(rb, ground, p[0], p[1], shape.radius, width, r, g, bl)
        } else {
            // both sides of the stroke and round caps
            val sm = smooth(p, n)
            val line = resample(sm, sm.size / 2, max(6f, shape.radius * 0.5f))
            val m = line.size / 2
            if (m < 2) {
                // all points of the stroke coincide: it is a disc
                ring(rb, ground, p[0], p[1], shape.radius, width, r, g, bl)
                return
            }
            for (side in 0 until 2) {
                val o = if (side == 0) shape.radius else -shape.radius
                var px = 0f; var py = 0f
                for (k in 0 until m) {
                    val i0 = max(0, k - 1); val i1 = min(m - 1, k + 1)
                    val dx = line[i1 * 2] - line[i0 * 2]; val dy = line[i1 * 2 + 1] - line[i0 * 2 + 1]
                    val l = max(1e-3f, hypot(dx, dy))
                    val x = line[k * 2] + dy / l * o
                    val y = line[k * 2 + 1] - dx / l * o
                    if (k > 0) groundLine(rb, ground, px, py, x, y, width, r, g, bl)
                    px = x; py = y
                }
            }
            for (end in 0 until 2) {
                val k = if (end == 0) 0 else m - 1
                val k2 = if (end == 0) 1 else m - 2
                val base = atan2(line[k * 2 + 1] - line[k2 * 2 + 1], line[k * 2] - line[k2 * 2])
                var px = 0f; var py = 0f
                for (s in 0..8) {
                    val a = base - (Math.PI / 2).toFloat() + (Math.PI * s / 8).toFloat()
                    val x = line[k * 2] + cos(a) * shape.radius
                    val y = line[k * 2 + 1] + sin(a) * shape.radius
                    if (s > 0) groundLine(rb, ground, px, py, x, y, width, r, g, bl)
                    px = x; py = y
                }
            }
        }
    }

    private fun selection(rb: RibbonBuilder, ground: Ground, enu: Enu, e: MapEditEntity) {
        val x = enu.east(e.lon).toFloat()
        val y = enu.north(e.lat).toFloat()
        val r = SELECT[0]; val g = SELECT[1]; val b = SELECT[2]
        when {
            // (a width of 1 is the widest HAIRLINE: constant on screen, never a fat band up close)
            EditKind.isBump(e.kind) -> {
                ring(rb, ground, x, y, EditConsensus.radiusOf(e), 1f, r, g, b)
                ring(rb, ground, x, y, 4f, 1f, r, g, b, 10)
            }
            e.kind == EditKind.AREA -> {
                val s = EditConsensus.shapeOf(e, enu)
                if (s != null) outline(rb, ground, s, 1f, r, g, b)
            }
            EditKind.isLine(e.kind) -> {
                val s = EditConsensus.shapeOf(e, enu) ?: return
                if (e.kind == EditKind.PISTE) {
                    outline(rb, ground, s, 1f, r, g, b)
                } else {
                    for (i in 0 until s.n) ring(rb, ground, s.pts[i * 2], s.pts[i * 2 + 1], 9f, 1f, r, g, b, 14)
                }
            }
            e.kind == EditKind.BUILDING -> outline(rb, ground, Shape(BuildingSpec.fromRow(e).footprint(x, y, 1.2f), 0f), 1f, r, g, b)
            // a ring just around the foot of the thing, at its true size
            else -> {
                val size = EditConsensus.propSizeOf(e)
                val radius = when (e.kind) {
                    EditKind.TREE -> (if (size > 0f) size else TREE_M) * 0.36f
                    EditKind.ROCK -> (if (size > 0f) size else ROCK_M) * 0.95f
                    EditKind.STATION -> 9f
                    EditKind.PYLON -> 3f
                    else -> 5f
                }
                ring(rb, ground, x, y, radius, 1f, r, g, b, 40)
            }
        }
    }

    // ------------------------------------------------------------------ lifts

    private const val STEEL_R = 0.27f
    private const val STEEL_G = 0.31f
    private const val STEEL_B = 0.39f

    /**
     * A lift somebody drew: base station, top station, the pylons where the author put them (or one
     * about every 90 m), and between them one or two cables with a little sag - or, for a magic carpet,
     * a belt on the snow.
     */
    /** A hand-drawn piste as a line for the ambient skiers: from its upper end, with its half width. */
    private fun ambPiste(out: ArrayList<AmbLine>, ground: Ground, line: FloatArray, half: Float, sub: String) {
        val n = line.size / 2
        if (n < 2 || out.size >= 200) return
        val xyz = FloatArray(n * 3)
        for (i in 0 until n) {
            xyz[i * 3] = line[i * 2]; xyz[i * 3 + 1] = line[i * 2 + 1]
            xyz[i * 3 + 2] = ground.z(line[i * 2], line[i * 2 + 1])
        }
        if (xyz[2] < xyz[(n - 1) * 3 + 2]) AmbientTrace.reverse(xyz, n)
        val grade = when (sub) {
            "red" -> AmbientWorld.GRADE_RED
            "black" -> AmbientWorld.GRADE_BLACK
            else -> AmbientWorld.GRADE_BLUE
        }
        out.add(AmbLine(xyz, n, null, half, grade))
    }

    private fun liftGeometry(
        rb: RibbonBuilder, patches: MeshBuilder, solids: MeshBuilder, exag: Float, ground: Ground, l: MLine, amb: ArrayList<AmbLine>,
    ) {
        val p = l.pts
        val n = p.size / 2
        if (n < 2) return
        val c = liftColor(l.sub)
        // a station building at each end, its open hall towards the line
        val up = Math.toDegrees(atan2((p[2] - p[0]).toDouble(), (p[3] - p[1]).toDouble())).toFloat()
        val down = Math.toDegrees(atan2((p[n * 2 - 4] - p[n * 2 - 2]).toDouble(), (p[n * 2 - 3] - p[n * 2 - 1]).toDouble())).toFloat()
        if (solids.size < MAX_PATCH_FLOATS) {
            val g = { gx: Float, gy: Float -> ground.z(gx, gy) }
            // (the hall ends where the cable begins: the building stands behind the end point)
            val sb = BuildingSpec.liftStation("bottom", up)
            BuildingMesh.bake(solids, sb, p[0] - sb.frontX() * sb.lengthM * 0.5f, p[1] - sb.frontY() * sb.lengthM * 0.5f, g, exag)
            val st = BuildingSpec.liftStation("top", down)
            BuildingMesh.bake(solids, st, p[n * 2 - 2] - st.frontX() * st.lengthM * 0.5f, p[n * 2 - 1] - st.frontY() * st.lengthM * 0.5f, g, exag)
        }
        if (l.sub == "carpet") {
            drapeRibbon(patches, ground, p, n, 2.2f, 0.20f, 0.21f, 0.24f, 0.95f, 2, 0.25f, 0.2f)
            for (i in 0 until n - 1) {
                for (side in 0 until 2) {
                    val dx = p[i * 2 + 2] - p[i * 2]; val dy = p[i * 2 + 3] - p[i * 2 + 1]
                    val len = max(1e-3f, hypot(dx, dy))
                    val o = if (side == 0) 2.4f else -2.4f
                    groundLine(rb, ground, p[i * 2] + dy / len * o, p[i * 2 + 1] - dx / len * o, p[i * 2 + 2] + dy / len * o, p[i * 2 + 3] - dx / len * o, 0.55f, c[0], c[1], c[2])
                }
            }
            val xyz = FloatArray(n * 3)
            for (i in 0 until n) {
                xyz[i * 3] = p[i * 2]; xyz[i * 3 + 1] = p[i * 2 + 1]; xyz[i * 3 + 2] = ground.z(p[i * 2], p[i * 2 + 1])
            }
            if (xyz[2] > xyz[(n - 1) * 3 + 2]) AmbientTrace.reverse(xyz, n)
            amb.add(AmbLine(xyz, n, null, 0f, AmbientWorld.LIFT_CARPET))
            return
        }
        val cableM = when (l.sub) {
            "gondola" -> 13f
            "tbar" -> 6.5f
            else -> 9f
        }
        val gap = if (l.sub == "tbar") 0f else if (l.sub == "gondola") 3.0f else 2.4f
        // supports: the given points, with extra pylons on long spans
        val sup = ArrayList<Float>()
        for (i in 0 until n - 1) {
            val ax = p[i * 2]; val ay = p[i * 2 + 1]
            val bx = p[i * 2 + 2]; val by = p[i * 2 + 3]
            val len = hypot(bx - ax, by - ay)
            val parts = if (n > 2) max(1, (len / 140f).toInt()) else max(1, Math.round(len / 90f))
            for (s in 0 until parts) {
                sup.add(ax + (bx - ax) * s / parts)
                sup.add(ay + (by - ay) * s / parts)
            }
        }
        sup.add(p[n * 2 - 2]); sup.add(p[n * 2 - 1])
        val m = sup.size / 2
        // the middle between the two cables, sample by sample: what the moving chairs / cabins / bars
        // of the crowd hang on (see AmbientWorld)
        val cable = ArrayList<Float>()
        for (k in 0 until m - 1) {
            val ax = sup[k * 2]; val ay = sup[k * 2 + 1]
            val bx = sup[k * 2 + 2]; val by = sup[k * 2 + 3]
            val len = max(1e-3f, hypot(bx - ax, by - ay))
            val sx = (by - ay) / len
            val sy = -(bx - ax) / len
            val za = ground.z(ax, ay)
            val zb = ground.z(bx, by)
            if (k > 0) {
                // pylon with its cross-arm
                rb.seg(ax, ay, za - 0.5f, ax, ay, za + cableM + 0.6f, 1.15f, STEEL_R, STEEL_G, STEEL_B)
                if (gap > 0f) {
                    val e = gap + 0.5f
                    rb.seg(ax - sx * e, ay - sy * e, za + cableM + 0.35f, ax + sx * e, ay + sy * e, za + cableM + 0.35f, 0.9f, STEEL_R, STEEL_G, STEEL_B)
                }
            }
            val steps = max(1, min(60, (len / 15f).toInt()))
            val sag = min(1.6f, 0.012f * len)
            for (side in 0 until (if (gap > 0f) 2 else 1)) {
                val o = if (gap <= 0f) 0f else if (side == 0) -gap else gap
                var px = ax + sx * o; var py = ay + sy * o
                var pz = za + cableM
                for (s in 1..steps) {
                    val t = s.toFloat() / steps
                    val x = ax + (bx - ax) * t
                    val y = ay + (by - ay) * t
                    val z = max(za + cableM + (zb - za) * t - sag * 4f * t * (1f - t), ground.z(x, y) + 3.5f)
                    rb.seg(px, py, pz, x + sx * o, y + sy * o, z, 1f, c[0], c[1], c[2])
                    px = x + sx * o; py = y + sy * o; pz = z
                    if (side == 0) {
                        if (s == 1 && k == 0) { cable.add(ax); cable.add(ay); cable.add(za + cableM) }
                        cable.add(x); cable.add(y); cable.add(z)
                    }
                }
            }
        }
        if (cable.size >= 6 && amb.size < 200) {
            val xyz = FloatArray(cable.size) { cable[it] }
            val cn = xyz.size / 3
            // (carriers go up from the lower end, whichever end was tapped first)
            if (xyz[2] > xyz[(cn - 1) * 3 + 2]) AmbientTrace.reverse(xyz, cn)
            val type = when (l.sub) {
                "gondola" -> AmbientWorld.LIFT_GONDOLA
                "tbar" -> AmbientWorld.LIFT_TBAR
                else -> AmbientWorld.LIFT_CHAIR
            }
            amb.add(AmbLine(xyz, cn, null, 0f, type, gap))
        }
    }
}
