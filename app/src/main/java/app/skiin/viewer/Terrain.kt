package app.skiin.viewer

import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One square piece of the surface mesh: indexed triangles with 16-bit indices, own bounding box. */
internal class TerrainTile(
    /** Position of the tile in the world (stable across rebuilds) and its cell size. */
    val key: Long,
    /** Content hash: an unchanged tile keeps its GL buffers across rebuilds. */
    val hash: Long,
    /** x, y, true z, dz/dx, dz/dy, fade (0..1), hollow (-1 ridge .. +1 hollow) per vertex. */
    val verts: FloatBuffer,
    val vertCount: Int,
    val idx: ShortBuffer,
    val idxCount: Int,
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
    val minZ: Float,
    val maxZ: Float,
    /** True when some vertex is on the fading rim of the surface (the tile must be alpha-blended). */
    val rim: Boolean,
)

/** Everything the renderer needs for the ground: mesh tiles, the piste texture and the lift lines. */
internal class TerrainMesh(
    val epoch: Int,
    val version: Long,
    val surface: TerrainSurface,
    val tiles: List<TerrainTile>,
    /**
     * RGBA8 piste FIELDS, not colours (the shader turns them into resolution-independent shapes):
     * R = ski-run traffic (0.5 = edge of the run), G = coded gradient of the run (blue, red, black are
     * thresholds on its code), B = slow-area traffic (0.5 = edge), A = how strongly the run covers the snow.
     */
    val tex: ByteBuffer,
    val texW: Int,
    val texH: Int,
    val texX0: Float,
    val texY0: Float,
    val texCell: Float,
    /** Lift ribbons: triangles, [RibbonBuilder.STRIDE] floats per vertex. */
    val lifts: FloatArray,
    val liftFloats: Int,
    val liftCount: Int,
    /** Content hash of [tex]: an unchanged texture is not uploaded again. */
    val texHash: Long,
    /** Signature of the map-edit overlay ([HeightOverlay]) this surface was built with. */
    val overlaySignature: Long,
    val cells: Int,
    val vertCount: Int,
    val triCount: Int,
    val buildMs: Long,
    /**
     * Official resort elevations ([TerrainBuilder.build], parameter official): what was added to them
     * to match the altitude datum of the recorded data (0 = no recorded data to compare with);
     * NaN = they were not used (none given, or they contradict the recorded ground).
     */
    val officialBias: Float = Float.NaN,
    val officialSignature: Long = 0L,
    /**
     * The line of every detected lift as it is drawn: x, y and the altitude of its cables, a sample
     * every 20 m from the base to the top (what the moving chairs hang on, see [AmbientWorld]).
     */
    val liftLines: List<FloatArray> = emptyList(),
)

/**
 * Turns the aggregated grid cells into the snowy surface. Pure CPU work, no Android UI / GL calls;
 * runs on the viewer's terrain thread. The cost depends on the number of CELLS, never on the number
 * of GPS fixes.
 *
 * 1. Pick the mesh cell size: the grid's own cell while the area is small, doubled until the dense
 *    raster stays under [MAX_DENSE] cells and the mesh under [VERT_BUDGET] vertices (level of detail
 *    for big resorts).
 * 2. Rasterise the cells; fill the holes between them with a pull-push pyramid (every gap is bridged
 *    with a distance-appropriate blend of the surrounding data), then smooth away the GPS noise.
 * 3. Distance transforms decide what is drawn: gaps between data up to about a kilometre are closed,
 *    beyond the outermost data only a narrow skirt remains whose rim fades out. Neighbouring runs
 *    merge into one hillside, but nothing is invented far away from any fix.
 * 4. Cut the raster into tiles of indexed triangles (16-bit indices, GLES2-safe).
 * 5. Classify the traffic into the piste field texture (run / gradient / slow-area fields that the
 *    fragment shader thresholds into crisp shapes at any zoom) and lay the lift ribbons (two sagging
 *    cables, pylons, stations) over the finished surface.
 */
internal object TerrainBuilder {

    const val TILE = 64
    /** Floats per surface vertex. */
    const val VERT_FLOATS = 7
    private const val MAX_DENSE = 1_200_000L
    private const val VERT_BUDGET = 230_000
    private const val MAX_TEXELS = 1_300_000L
    private const val MAX_FINE_TEXELS = 3_200_000L
    private const val MAX_TEX_DIM = 2048
    const val CABLE_M = 9f

    private val EMPTY_OFFICIAL = FloatArray(0)
    /** Fewer recorded cells than this (0.15 square kilometres): the official map defines the area. */
    private const val OFFICIAL_LITTLE_CELLS = 1500
    /** Official and recorded heights that scatter more than this are not the same ground. */
    private const val OFFICIAL_MAX_SPREAD_M = 40f
    /** Weight of a cell that only the official map knows (a "known" cell: it is not smoothed away). */
    private const val OFFICIAL_WEIGHT = 0.5f

    // piste colours (sRGB-ish floats)
    private val BLUE = floatArrayOf(0.12f, 0.45f, 0.95f)
    private val RED = floatArrayOf(0.90f, 0.14f, 0.16f)
    private val BLACK = floatArrayOf(0.09f, 0.09f, 0.11f)
    private val GREY = floatArrayOf(0.56f, 0.59f, 0.63f)

    /**
     * [overlay] = what the map suggestions add: spots where the surface must exist although nobody
     * skied there (seeds; their height is interpolated from the surrounding data) and the combined
     * height changes of all authors.
     */
    /**
     * [official] = x, y, elevation triples from the official map of the resort ([ResortScene.seeds]):
     * where nobody recorded anything they stand in for the ground, so the resort shows as a light 3D
     * skeleton. Recorded cells always win. With plenty of recorded data the official points are
     * treated like map suggestions (they may extend the raster only as far as that costs no
     * resolution, see [seedBox]); with little or none they define the area.
     */
    fun build(
        s: GridSnapshot,
        overlay: HeightOverlay = HeightOverlay.EMPTY,
        minCell: Float = 0f,
        official: FloatArray = EMPTY_OFFICIAL,
        officialSignature: Long = 0L,
    ): TerrainMesh? {
        var off = official
        if (s.n == 0 && off.size < 9) return null
        val t0 = SystemClock.elapsedRealtime()
        val g = s.cell
        var minIx = Int.MAX_VALUE; var maxIx = Int.MIN_VALUE
        var minIy = Int.MAX_VALUE; var maxIy = Int.MIN_VALUE
        for (i in 0 until s.n) {
            val x = s.ix[i]; val y = s.iy[i]
            if (x < minIx) minIx = x
            if (x > maxIx) maxIx = x
            if (y < minIy) minIy = y
            if (y > maxIy) maxIy = y
        }
        // ---- official elevations against the recorded ground: one datum (GPS heights may be
        // ellipsoidal, about 50 m above sea level heights in the Alps), or not the same ground at all
        var officialBias = if (off.size >= 9) 0f else Float.NaN
        if (off.size >= 9 && s.n > 0) {
            val own = HashMap<Long, Float>(s.n * 2)
            for (i in 0 until s.n) if (s.gw[i] >= 1f) own[(s.ix[i].toLong() shl 32) or (s.iy[i].toLong() and 0xFFFFFFFFL)] = s.gz[i]
            val diffs = FloatArray(min(off.size / 3, 4000))
            var nd = 0
            var k3 = 0
            val stride3 = 3 * max(1, off.size / 3 / 20_000)
            while (k3 + 2 < off.size && nd < diffs.size) {
                val z = own[(floor(off[k3] / g).toLong() shl 32) or (floor(off[k3 + 1] / g).toLong() and 0xFFFFFFFFL)]
                if (z != null) diffs[nd++] = z - off[k3 + 2]
                k3 += stride3
            }
            if (nd >= 30) {
                java.util.Arrays.sort(diffs, 0, nd)
                val spread = (diffs[nd * 3 / 4] - diffs[nd / 4]) / 2f
                if (spread > OFFICIAL_MAX_SPREAD_M) {
                    // (e.g. the invented demo mountain standing in a real resort)
                    officialBias = Float.NaN
                    off = EMPTY_OFFICIAL
                } else {
                    officialBias = diffs[nd / 2]
                }
            }
        }
        var offXY = EMPTY_OFFICIAL
        if (off.size >= 9) {
            offXY = FloatArray(off.size / 3 * 2)
            var a = 0
            var b = 0
            while (a + 2 < off.size) { offXY[b++] = off[a]; offXY[b++] = off[a + 1]; a += 3 }
            if (s.n < OFFICIAL_LITTLE_CELLS) {
                // (hardly any recorded data: the official map is the area)
                var b2 = 0
                while (b2 + 1 < offXY.size) {
                    val cx = floor(offXY[b2] / g).toInt(); val cy = floor(offXY[b2 + 1] / g).toInt()
                    if (cx < minIx) minIx = cx
                    if (cx > maxIx) maxIx = cx
                    if (cy < minIy) minIy = cy
                    if (cy > maxIy) maxIy = cy
                    b2 += 2
                }
            }
        }
        val spanX = (maxIx - minIx + 1) * g
        val spanY = (maxIy - minIy + 1) * g
        val diag = hypot(spanX, spanY)
        // how far the surface reaches beyond the outermost data ...
        val reach = (0.06f * diag).coerceIn(120f, 300f)
        // ... and how wide a gap BETWEEN data is still bridged (half width): runs on one slope merge
        // into a single hillside, but nothing is ever drawn farther than this from a real fix
        val close = (0.25f * diag).coerceIn(reach + 100f, 1200f)
        // suggestions outside the recorded area extend the raster - but never at the price of the
        // resolution: a stray record far away must not cost everybody the sharpness of the mesh and
        // of the pistes (see [seedBox])
        val seeds = if (offXY.isEmpty()) overlay.seeds else if (overlay.seeds.isEmpty()) offXY else overlay.seeds + offXY
        var cs0 = g
        while (cs0 < minCell && cs0 < 320f) cs0 *= 2f
        val box = seedBox(intArrayOf(minIx, maxIx, minIy, maxIy), seeds, g, reach, max(3000f, diag), cs0)
        minIx = box[0]; maxIx = box[1]; minIy = box[2]; maxIy = box[3]
        var k: Int

        var cs = cs0
        var ox: Float
        var oy: Float
        var nx: Int
        var ny: Int
        var dist: IntArray
        var cover: IntArray
        var coverLimit: Int
        while (true) {
            val tileM = TILE * cs
            ox = floor((minIx * g - reach) / tileM) * tileM
            oy = floor((minIy * g - reach) / tileM) * tileM
            nx = ceil(((maxIx + 1) * g + reach - ox) / tileM).toInt() * TILE
            ny = ceil(((maxIy + 1) * g + reach - oy) / tileM).toInt() * TILE
            if (nx.toLong() * ny > MAX_DENSE) {
                cs *= 2f
                continue
            }
            // distance (in thirds of a cell) to the nearest cell with any data
            dist = IntArray(nx * ny) { FAR }
            for (i in 0 until s.n) {
                val cx = floor(((s.ix[i] + 0.5f) * g - ox) / cs).toInt()
                val cy = floor(((s.iy[i] + 0.5f) * g - oy) / cs).toInt()
                if (cx in 0 until nx && cy in 0 until ny) dist[cy * nx + cx] = 0
            }
            k = 0
            while (k + 1 < seeds.size) {
                val cx = floor((seeds[k] - ox) / cs).toInt()
                val cy = floor((seeds[k + 1] - oy) / cs).toInt()
                k += 2
                if (cx in 0 until nx && cy in 0 until ny) dist[cy * nx + cx] = 0
            }
            chamfer(dist, nx, ny)
            // morphological closing: grow the data by [close], then shrink back so that only [reach]
            // remains outside it. cover = distance to the outside of the grown area.
            val closeU = (close / cs * 3f).toInt()
            cover = IntArray(nx * ny)
            for (y in 0 until ny) {
                val edgeY = y == 0 || y == ny - 1
                for (x in 0 until nx) {
                    val o = y * nx + x
                    val d = dist[o]
                    cover[o] = if (d >= closeU) 0 else if (edgeY || x == 0 || x == nx - 1) closeU - d else FAR
                }
            }
            chamfer(cover, nx, ny)
            coverLimit = closeU - (reach / cs * 3f).toInt()
            var covered = 0
            for (d in cover) if (d > coverLimit) covered++
            if (covered > VERT_BUDGET && cs < 320f) {
                cs *= 2f
                continue
            }
            break
        }
        val total = nx * ny

        // ---- heights: weighted cell means, holes filled by pull-push, then smoothed
        var v = FloatArray(total)
        val w = FloatArray(total)
        for (i in 0 until s.n) {
            val cw: Float
            val cz: Float
            if (s.gw[i] > 0f) {
                // quality-weighted fixes, and distinct passes: a cell that several runs crossed is
                // trusted fully, a cell that one pass touched only shapes the ground together with
                // its neighbours
                val passes = s.down[i] + s.up[i] + s.slow[i]
                cw = min(1f, s.gw[i] * 0.5f) * (if (passes >= 3) 1f else if (passes == 2) 0.9f else 0.8f)
                cz = s.gz[i]
            } else if (s.lw[i] > 0f) {
                // only lift riders passed here (they hang an unknown height above the snow): a very weak
                // hint that only matters where no real ground is known for a kilometre or so
                cw = 0.002f
                cz = s.lz[i] - HeightField.LIFT_CLEARANCE_M
            } else {
                continue
            }
            val cx = floor(((s.ix[i] + 0.5f) * g - ox) / cs).toInt()
            val cy = floor(((s.iy[i] + 0.5f) * g - oy) / cs).toInt()
            if (cx !in 0 until nx || cy !in 0 until ny) continue
            val o = cy * nx + cx
            v[o] += cw * cz
            w[o] += cw
        }
        var any = false
        for (i in 0 until total) {
            if (w[i] > 0f) {
                v[i] /= w[i]
                if (w[i] > 1f) w[i] = 1f
                any = true
            }
        }
        // ---- the official elevations fill in where nothing solid was recorded
        if (off.size >= 9) {
            val oz = FloatArray(total)
            val on = ShortArray(total)
            var a = 0
            while (a + 2 < off.size) {
                val cx = floor((off[a] - ox) / cs).toInt()
                val cy = floor((off[a + 1] - oy) / cs).toInt()
                if (cx in 0 until nx && cy in 0 until ny) {
                    val o = cy * nx + cx
                    if (on[o] < 30000) { oz[o] += off[a + 2]; on[o]++ }
                }
                a += 3
            }
            val bias = if (officialBias.isNaN()) 0f else officialBias
            for (i in 0 until total) {
                if (on[i] > 0 && w[i] < 0.2f) {
                    v[i] = oz[i] / on[i] + bias
                    w[i] = OFFICIAL_WEIGHT
                    any = true
                }
            }
        }
        if (!any) return null
        val known = BooleanArray(total)
        // (0.2 = the old 0.25 for a cell that a single pass touched: the pass weighting decides how cells
        // are AVERAGED into a coarser mesh cell, not whether a recorded cell counts as known ground)
        for (i in 0 until total) known[i] = w[i] >= 0.2f
        pullPush(v, w, nx, ny)
        val tmp = FloatArray(total)
        // relax the filled-in cells between the known ones (the pyramid fill is a little blocky)
        val keep = FloatArray(total)
        for (p in 0 until 10) {
            System.arraycopy(v, 0, keep, 0, total)
            blur(v, tmp, nx, ny)
            for (i in 0 until total) if (known[i]) v[i] = keep[i]
        }
        val passes = if (cs <= 10f) 3 else if (cs <= 20f) 2 else 1
        for (p in 0 until passes) {
            blur(v, tmp, nx, ny)
        }

        // ---- what the users say the ground really looks like (hills, valleys), all authors combined
        if (overlay.sources.isNotEmpty()) {
            val touched = BooleanArray(total)
            val sb = FloatArray(4)
            for (src in overlay.sources) {
                src.bounds(sb)
                val x0 = sb[0]; val x1 = sb[1]; val y0 = sb[2]; val y1 = sb[3]
                val ix0 = max(0, floor((x0 - ox) / cs - 0.5f).toInt())
                val ix1 = min(nx - 1, ceil((x1 - ox) / cs - 0.5f).toInt())
                val iy0 = max(0, floor((y0 - oy) / cs - 0.5f).toInt())
                val iy1 = min(ny - 1, ceil((y1 - oy) / cs - 0.5f).toInt())
                for (yy in iy0..iy1) for (xx in ix0..ix1) touched[yy * nx + xx] = true
            }
            val sum = FloatArray(max(1, overlay.authorCount))
            val wt = FloatArray(max(1, overlay.authorCount))
            // the change as a raster of its own, smoothed a little before it is added: a 10 m mesh cannot
            // show a flank steeper than a cell, it would only show up as streaks in the shading
            val dz = FloatArray(total)
            for (yy in 0 until ny) {
                val py = oy + (yy + 0.5f) * cs
                for (xx in 0 until nx) {
                    val o = yy * nx + xx
                    if (touched[o]) dz[o] = overlay.delta(ox + (xx + 0.5f) * cs, py, sum, wt)
                }
            }
            blur(dz, tmp, nx, ny)
            if (cs <= 10f) blur(dz, tmp, nx, ny)
            for (i in 0 until total) v[i] += dz[i]
        }

        // ---- coverage
        val fade = ByteArray(total)
        val band = max(3f, reach * 0.4f / cs * 3f)
        for (i in 0 until total) {
            val m = cover[i] - coverLimit
            if (m > 0) {
                val t = (m / band).coerceIn(0f, 1f)
                fade[i] = max(1, (t * t * (3f - 2f * t) * 255f).toInt()).toByte()
            }
        }
        val surface = TerrainSurface(ox, oy, cs, nx, ny, v, fade)

        // ---- hollows and ridges: the surface compared with its own wide average (about 45 m around),
        // shaded like ambient occlusion so that the relief reads on white also without hard shadows
        val hollow = v.copyOf()
        val hr = max(2, (45f / cs).toInt())
        boxBlur(hollow, tmp, nx, ny, hr)
        boxBlur(hollow, tmp, nx, ny, hr)
        val hInv = 1f / (0.07f * hr * cs)
        for (i in 0 until total) hollow[i] = ((hollow[i] - v[i]) * hInv).coerceIn(-1f, 1f)

        // ---- mesh tiles
        val tiles = ArrayList<TerrainTile>()
        val side = TILE + 1
        val map = IntArray(side * side)
        val vbuf = FloatArray(side * side * VERT_FLOATS)
        val ibuf = ShortArray(TILE * TILE * 6)
        var vertTotal = 0
        var triTotal = 0
        val inv2 = 1f / (2f * cs)
        for (ty in 0 until ny / TILE) {
            for (tx in 0 until nx / TILE) {
                val bx = tx * TILE
                val by = ty * TILE
                var nv = 0
                var hash = 1125899906842597L
                var minZ = Float.MAX_VALUE
                var maxZ = -Float.MAX_VALUE
                var rim = false
                for (j in 0 until side) {
                    val cy = by + j
                    for (i in 0 until side) {
                        val cx = bx + i
                        var id = -1
                        if (cx < nx && cy < ny) {
                            val o = cy * nx + cx
                            val f = fade[o].toInt() and 0xFF
                            if (f != 0) {
                                if (f != 255) rim = true
                                id = nv
                                val z = v[o]
                                val zl = v[if (cx > 0) o - 1 else o]
                                val zr = v[if (cx < nx - 1) o + 1 else o]
                                val zd = v[if (cy > 0) o - nx else o]
                                val zu = v[if (cy < ny - 1) o + nx else o]
                                val q = nv * VERT_FLOATS
                                vbuf[q] = ox + (cx + 0.5f) * cs
                                vbuf[q + 1] = oy + (cy + 0.5f) * cs
                                vbuf[q + 2] = z
                                vbuf[q + 3] = (zr - zl) * inv2
                                vbuf[q + 4] = (zu - zd) * inv2
                                vbuf[q + 5] = f / 255f
                                vbuf[q + 6] = hollow[o]
                                if (z < minZ) minZ = z
                                if (z > maxZ) maxZ = z
                                hash = hash * 31 + java.lang.Float.floatToRawIntBits(z) + f * 131 + (zr - zl).toRawBits()
                                hash = hash * 31 + (hollow[o] * 64f).toInt()
                                nv++
                            }
                        }
                        map[j * side + i] = id
                    }
                }
                if (nv < 3) continue
                var ni = 0
                for (j in 0 until TILE) {
                    for (i in 0 until TILE) {
                        val a = map[j * side + i]
                        val b = map[j * side + i + 1]
                        val c = map[(j + 1) * side + i]
                        val d = map[(j + 1) * side + i + 1]
                        if (a < 0 || b < 0 || c < 0 || d < 0) continue
                        ibuf[ni++] = a.toShort(); ibuf[ni++] = b.toShort(); ibuf[ni++] = d.toShort()
                        ibuf[ni++] = a.toShort(); ibuf[ni++] = d.toShort(); ibuf[ni++] = c.toShort()
                    }
                }
                if (ni == 0) continue
                hash = hash * 31 + ni
                val vb = GlUtil.floatBuffer(nv * VERT_FLOATS)
                vb.put(vbuf, 0, nv * VERT_FLOATS)
                vb.position(0)
                val ib = ByteBuffer.allocateDirect(ni * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
                ib.put(ibuf, 0, ni)
                ib.position(0)
                val key = ((floor(ox / cs).toLong() + bx) shl 34) xor ((floor(oy / cs).toLong() + by) shl 8) xor cs.toLong()
                tiles.add(
                    TerrainTile(
                        key, hash, vb, nv, ib, ni,
                        ox + (bx + 0.5f) * cs, ox + (bx + TILE + 0.5f) * cs,
                        oy + (by + 0.5f) * cs, oy + (by + TILE + 0.5f) * cs,
                        minZ, maxZ, rim,
                    )
                )
                vertTotal += nv
                triTotal += ni / 3
            }
        }

        // ---- piste texture
        var tc = g
        var tw = (nx * cs / tc).toInt()
        var th = (ny * cs / tc).toInt()
        while (tw > MAX_TEX_DIM || th > MAX_TEX_DIM || tw.toLong() * th > MAX_TEXELS) {
            tc *= 2f
            tw = (nx * cs / tc).toInt()
            th = (ny * cs / tc).toInt()
        }
        // small areas get twice the resolution (interpolated), which rounds the edges of the pistes
        var fine = if (tw * 2 <= MAX_TEX_DIM && th * 2 <= MAX_TEX_DIM && tw.toLong() * th * 4 <= MAX_FINE_TEXELS) 2 else 1
        val tex: ByteBuffer
        if (s.n == 0) {
            // only the official skeleton, no recorded traffic: an empty field of a few texels says the same
            // as megabytes of zeros (and saves seconds of blurring them)
            tw = 8
            th = 8
            fine = 1
            tc = max(nx, ny) * cs / 8f
            tex = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
        } else {
            tex = pisteTexture(s, ox, oy, tc, tw, th, fine)
        }

        // ---- lifts
        val lb = RibbonBuilder(4096)
        val liftLines = ArrayList<FloatArray>(s.lifts.size)
        for (l in s.lifts) liftGeometry(lb, l, surface)?.let { liftLines.add(it) }

        val ms = SystemClock.elapsedRealtime() - t0
        return TerrainMesh(
            s.epoch, s.version, surface, tiles, tex, tw * fine, th * fine, ox, oy, tc / fine,
            lb.data, lb.size, s.lifts.size, texHash(tex), overlay.signature, s.n, vertTotal, triTotal, ms,
            officialBias, officialSignature, liftLines,
        )
    }

    /**
     * Mesh cell size that the dense raster of a box of grid cells needs, and the texel size of its
     * piste texture (index 0 and 1). Pure arithmetic, the same rules as in [build].
     */
    internal fun rasterQuality(box: IntArray, g: Float, reach: Float, cs0: Float): FloatArray {
        var cs = cs0
        var nx: Int
        var ny: Int
        while (true) {
            val tileM = TILE * cs
            val ox = floor((box[0] * g - reach) / tileM) * tileM
            val oy = floor((box[2] * g - reach) / tileM) * tileM
            nx = ceil(((box[1] + 1) * g + reach - ox) / tileM).toInt() * TILE
            ny = ceil(((box[3] + 1) * g + reach - oy) / tileM).toInt() * TILE
            if (nx.toLong() * ny > MAX_DENSE && cs < 100_000f) {
                cs *= 2f
                continue
            }
            break
        }
        var tc = g
        var tw = (nx * cs / tc).toInt()
        var th = (ny * cs / tc).toInt()
        while (tw > MAX_TEX_DIM || th > MAX_TEX_DIM || tw.toLong() * th > MAX_TEXELS) {
            tc *= 2f
            tw = (nx * cs / tc).toInt()
            th = (ny * cs / tc).toInt()
        }
        val fine = if (tw * 2 <= MAX_TEX_DIM && th * 2 <= MAX_TEX_DIM && tw.toLong() * th * 4 <= MAX_FINE_TEXELS) 2 else 1
        return floatArrayOf(cs, tc / fine)
    }

    /**
     * The box of grid cells ([dataBox] = min ix, max ix, min iy, max iy of the recorded data) widened to
     * the seeds of the map suggestions - as far as that costs nothing: seeds are taken from within
     * [limit] metres of the data, and that distance is halved until the mesh cell and the piste texel
     * are the ones the data alone would get. Seeds left outside are simply not part of the surface (the
     * objects there are drawn at the nearest known height).
     */
    internal fun seedBox(dataBox: IntArray, seeds: FloatArray, g: Float, reach: Float, limit: Float, cs0: Float): IntArray {
        if (seeds.size < 2) return dataBox
        val want = rasterQuality(dataBox, g, reach, cs0)
        var lim = limit
        while (true) {
            val box = dataBox.copyOf()
            val x0 = dataBox[0] * g - lim; val x1 = (dataBox[1] + 1) * g + lim
            val y0 = dataBox[2] * g - lim; val y1 = (dataBox[3] + 1) * g + lim
            var k = 0
            while (k + 1 < seeds.size) {
                val sx = seeds[k]; val sy = seeds[k + 1]
                k += 2
                if (sx < x0 || sx > x1 || sy < y0 || sy > y1) continue
                val cx = floor(sx / g).toInt(); val cy = floor(sy / g).toInt()
                if (cx < box[0]) box[0] = cx
                if (cx > box[1]) box[1] = cx
                if (cy < box[2]) box[2] = cy
                if (cy > box[3]) box[3] = cy
            }
            if (lim <= 0f) return box
            val got = rasterQuality(box, g, reach, cs0)
            if (got[0] == want[0] && got[1] == want[1]) return box
            lim = if (lim > 150f) lim / 2f else 0f
        }
    }

    private fun texHash(b: ByteBuffer): Long {
        var h = 1125899906842597L
        val n = b.capacity()
        var i = 0
        while (i + 8 <= n) {
            h = h * 31 + b.getLong(i)
            i += 8
        }
        while (i < n) {
            h = h * 31 + b.get(i)
            i++
        }
        return h * 31 + n
    }

    // ------------------------------------------------------------------ raster helpers

    private const val FAR = 1 shl 28

    /** Two-pass 3-4 chamfer distance transform, in place. */
    private fun chamfer(d: IntArray, nx: Int, ny: Int) {
        for (y in 0 until ny) {
            val row = y * nx
            for (x in 0 until nx) {
                val o = row + x
                var m = d[o]
                if (m == 0) continue
                if (x > 0 && d[o - 1] + 3 < m) m = d[o - 1] + 3
                if (y > 0) {
                    if (d[o - nx] + 3 < m) m = d[o - nx] + 3
                    if (x > 0 && d[o - nx - 1] + 4 < m) m = d[o - nx - 1] + 4
                    if (x < nx - 1 && d[o - nx + 1] + 4 < m) m = d[o - nx + 1] + 4
                }
                d[o] = m
            }
        }
        for (y in ny - 1 downTo 0) {
            val row = y * nx
            for (x in nx - 1 downTo 0) {
                val o = row + x
                var m = d[o]
                if (m == 0) continue
                if (x < nx - 1 && d[o + 1] + 3 < m) m = d[o + 1] + 3
                if (y < ny - 1) {
                    if (d[o + nx] + 3 < m) m = d[o + nx] + 3
                    if (x < nx - 1 && d[o + nx + 1] + 4 < m) m = d[o + nx + 1] + 4
                    if (x > 0 && d[o + nx - 1] + 4 < m) m = d[o + nx - 1] + 4
                }
                d[o] = m
            }
        }
    }

    /**
     * Pull-push hole filling: average the known samples into ever coarser levels, then walk back down
     * and complete every cell that is not fully known from the (bilinearly interpolated) coarser level.
     * On return [v] is defined everywhere.
     */
    private fun pullPush(v: FloatArray, w: FloatArray, nx: Int, ny: Int) {
        val vs = ArrayList<FloatArray>()
        val ws = ArrayList<FloatArray>()
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        vs.add(v); ws.add(w); xs.add(nx); ys.add(ny)
        var cx = nx
        var cy = ny
        while (cx > 1 || cy > 1) {
            val px = cx
            val py = cy
            cx = (cx + 1) / 2
            cy = (cy + 1) / 2
            val pv = vs[vs.size - 1]
            val pw = ws[ws.size - 1]
            val nv = FloatArray(cx * cy)
            val nw = FloatArray(cx * cy)
            for (y in 0 until py) {
                val ro = (y shr 1) * cx
                val pr = y * px
                for (x in 0 until px) {
                    val ww = pw[pr + x]
                    if (ww <= 0f) continue
                    val o = ro + (x shr 1)
                    nv[o] += ww * pv[pr + x]
                    nw[o] += ww
                }
            }
            for (i in nv.indices) {
                if (nw[i] > 0f) {
                    nv[i] /= nw[i]
                    if (nw[i] > 1f) nw[i] = 1f
                }
            }
            vs.add(nv); ws.add(nw); xs.add(cx); ys.add(cy)
        }
        for (l in vs.size - 2 downTo 0) {
            val fv = vs[l]
            val fw = ws[l]
            val fx = xs[l]
            val fy = ys[l]
            val cv = vs[l + 1]
            val ccx = xs[l + 1]
            val ccy = ys[l + 1]
            for (y in 0 until fy) {
                val gy = (y + 0.5f) * 0.5f - 0.5f
                var y0 = floor(gy).toInt()
                val ty = gy - y0
                var y1 = y0 + 1
                if (y0 < 0) y0 = 0
                if (y1 > ccy - 1) y1 = ccy - 1
                if (y0 > ccy - 1) y0 = ccy - 1
                for (x in 0 until fx) {
                    val o = y * fx + x
                    val ww = fw[o]
                    if (ww >= 1f) continue
                    val gx = (x + 0.5f) * 0.5f - 0.5f
                    var x0 = floor(gx).toInt()
                    val tx = gx - x0
                    var x1 = x0 + 1
                    if (x0 < 0) x0 = 0
                    if (x1 > ccx - 1) x1 = ccx - 1
                    if (x0 > ccx - 1) x0 = ccx - 1
                    val a = cv[y0 * ccx + x0] + (cv[y0 * ccx + x1] - cv[y0 * ccx + x0]) * tx
                    val b = cv[y1 * ccx + x0] + (cv[y1 * ccx + x1] - cv[y1 * ccx + x0]) * tx
                    val c = a + (b - a) * ty
                    fv[o] = ww * fv[o] + (1f - ww) * c
                    fw[o] = 1f
                }
            }
        }
    }

    /** Separable 1-2-1 blur, in place ([tmp] is scratch of the same size). */
    private fun blur(a: FloatArray, tmp: FloatArray, nx: Int, ny: Int) {
        for (y in 0 until ny) {
            val r = y * nx
            for (x in 0 until nx) {
                val l = a[r + if (x > 0) x - 1 else x]
                val rr = a[r + if (x < nx - 1) x + 1 else x]
                tmp[r + x] = (l + 2f * a[r + x] + rr) * 0.25f
            }
        }
        for (y in 0 until ny) {
            val r = y * nx
            val u = if (y > 0) r - nx else r
            val d = if (y < ny - 1) r + nx else r
            for (x in 0 until nx) {
                a[r + x] = (tmp[u + x] + 2f * tmp[r + x] + tmp[d + x]) * 0.25f
            }
        }
    }

    /** Separable box blur of radius [r] cells with running sums (edges clamp), in place. */
    private fun boxBlur(a: FloatArray, tmp: FloatArray, nx: Int, ny: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (y in 0 until ny) {
            val row = y * nx
            var sum = 0f
            for (k in -r..r) sum += a[row + k.coerceIn(0, nx - 1)]
            for (x in 0 until nx) {
                tmp[row + x] = sum * inv
                sum += a[row + min(nx - 1, x + r + 1)] - a[row + max(0, x - r)]
            }
        }
        for (x in 0 until nx) {
            var sum = 0f
            for (k in -r..r) sum += tmp[k.coerceIn(0, ny - 1) * nx + x]
            for (y in 0 until ny) {
                a[y * nx + x] = sum * inv
                sum += tmp[min(ny - 1, y + r + 1) * nx + x] - tmp[max(0, y - r) * nx + x]
            }
        }
    }

    // ------------------------------------------------------------------ pistes

    /** Run field value that becomes 0.5 in the texture = the edge of a drawn run. */
    private const val RUN_EDGE = 0.75f
    private const val SLOW_EDGE = 0.8f
    private const val RUN_SATURATION = 2.5f
    /** Texture codes ([gradeCode]) of the blue / red limit (25 %) and of the red / black limit (40 %). */
    const val GRADE_CODE_RED = 0.26f
    const val GRADE_CODE_BLACK = 0.68f

    /**
     * Gradient -> 0..1 for the texture's 8-bit G channel. Piecewise linear and monotonic, steep around
     * the two limits (25 % and 40 %): there one step of the 8 bits is 0.07 % of gradient instead of
     * 0.3 %, so the border between two difficulties is a smooth line and not a staircase of texels.
     */
    private fun gradeCode(g: Float): Float = when {
        g <= 0.22f -> max(0f, g) / 0.22f * 0.10f
        g <= 0.28f -> 0.10f + (g - 0.22f) / 0.06f * 0.32f
        g <= 0.37f -> 0.42f + (g - 0.28f) / 0.09f * 0.10f
        g <= 0.43f -> 0.52f + (g - 0.37f) / 0.06f * 0.32f
        else -> 0.84f + min(1f, (g - 0.43f) / 0.37f) * 0.16f
    }

    /**
     * Piste fields per texel from the traffic counts. Nothing here is a colour: the fragment shader
     * reconstructs every field with a bicubic filter and thresholds it per screen pixel, so the edge of
     * a run and the border between two difficulties are smooth curves that stay sharp at any zoom.
     *
     *  R  ski-run traffic: descending passes where they dominate (not lift traffic, not a standing
     *     area), scaled so that 0.5 is the edge of the run
     *  G  gradient of those passes ([gradeCode]), smoothed far wider than the traffic so that the
     *     colour does not flicker along a run: blue up to 25 %, red up to 40 %, black above
     *  B  slow / standing traffic outside the runs (grey areas), 0.5 = edge
     *  A  distance to the centre line of the run, [CENTRE_RANGE_M] metres = 1 (see [centreDistance]).
     *     From afar the shader draws only a slim band around that line, so every run becomes an even
     *     map line however wide it really is; runs with very little traffic get a few metres added, which
     *     hides them while the lines are slim
     */
    private fun pisteTexture(s: GridSnapshot, ox: Float, oy: Float, tc: Float, tw: Int, th: Int, fine: Int): ByteBuffer {
        val n = tw * th
        val dn = FloatArray(n)
        val up = FloatArray(n)
        val sl = FloatArray(n)
        val gr = FloatArray(n)
        val g = s.cell
        for (i in 0 until s.n) {
            val d = s.down[i].toInt()
            val u = s.up[i].toInt()
            val q = s.slow[i].toInt()
            if (d == 0 && u == 0 && q == 0) continue
            val cx = floor(((s.ix[i] + 0.5f) * g - ox) / tc).toInt()
            val cy = floor(((s.iy[i] + 0.5f) * g - oy) / tc).toInt()
            if (cx !in 0 until tw || cy !in 0 until th) continue
            val o = cy * tw + cx
            dn[o] += d.toFloat()
            up[o] += u.toFloat()
            sl[o] += q.toFloat()
            gr[o] += s.grad[i]
        }
        val tmp = FloatArray(n)
        val gd = dn.copyOf()
        val r = max(1, (45f / tc).toInt())
        for (p in 0 until 3) {
            boxBlur(gr, tmp, tw, th, r)
            boxBlur(gd, tmp, tw, th, r)
        }
        blur(dn, tmp, tw, th)
        blur(up, tmp, tw, th)
        blur(sl, tmp, tw, th)
        // per coarse texel: the fields (dn / up / sl are reused as run / grade / slow, st = opacity)
        val st = FloatArray(n)
        for (i in 0 until n) {
            // the 1-2-1 blur is normalised; scale back so a lone pass counts about 2 on its line
            val d = dn[i] * 4f
            val u = up[i] * 4f
            val q = sl[i] * 4f
            val isRun = d >= 0.34f * u && !(q > d * 1.2f && q >= 2f)
            val run = if (isRun) d else 0f
            // the SHAPE of a run must not follow how busy each cell happens to be (that makes lumpy
            // edges): saturate the traffic, then smooth it along and across the run
            dn[i] = min(run, RUN_SATURATION)
            st[i] = (0.60f + 0.05f * run).coerceAtMost(0.92f)
            sl[i] = if (run < RUN_EDGE && q >= u * 0.5f) min(q, RUN_SATURATION) else 0f
            up[i] = if (gd[i] > 1e-6f) gr[i] / gd[i] else 0f
        }
        val smooth = if (tc <= 10f) 3 else if (tc <= 20f) 2 else 1
        for (p in 0 until smooth) blur(dn, tmp, tw, th)
        blur(sl, tmp, tw, th)
        blur(st, tmp, tw, th)
        blur(st, tmp, tw, th)
        val ow = tw * fine
        val oh = th * fine
        val out = ByteBuffer.allocateDirect(ow * oh * 4).order(ByteOrder.nativeOrder())
        val inv = 1f / fine
        val runK = 127.5f / RUN_EDGE
        val slowK = 127.5f / SLOW_EDGE
        // The centre lines of the runs. For an area of ordinary size they are found at the resolution
        // of the texture itself (from the interpolated run field, pass 1); for a very large one at the
        // coarse resolution, so that the working memory stays a few megabytes per array.
        val fineCentre = fine > 1 && ow.toLong() * oh <= MAX_FINE_CENTRE_TEXELS
        var runF: FloatArray? = null
        val centre: FloatArray
        if (fineCentre) {
            val rf = FloatArray(ow * oh)
            for (y in 0 until oh) {
                val fy = ((y + 0.5f) * inv - 0.5f).coerceIn(0f, (th - 1).toFloat())
                val y0 = min(fy.toInt(), max(0, th - 2))
                val y1 = min(y0 + 1, th - 1)
                val ty = fy - y0
                for (x in 0 until ow) {
                    val fx = ((x + 0.5f) * inv - 0.5f).coerceIn(0f, (tw - 1).toFloat())
                    val x0 = min(fx.toInt(), max(0, tw - 2))
                    val x1 = min(x0 + 1, tw - 1)
                    val tx = fx - x0
                    rf[y * ow + x] = dn[y0 * tw + x0] * (1f - tx) * (1f - ty) + dn[y0 * tw + x1] * tx * (1f - ty) +
                        dn[y1 * tw + x0] * (1f - tx) * ty + dn[y1 * tw + x1] * tx * ty
                }
            }
            runF = rf
            centre = centreDistance(rf, ow, oh, tc / fine)
        } else {
            centre = centreDistance(dn, tw, th, tc)
        }
        // pass 2: the texels
        val px = ByteArray(ow * 4)
        val centreK = 255f / CENTRE_RANGE_M
        for (y in 0 until oh) {
            val fy = ((y + 0.5f) * inv - 0.5f).coerceIn(0f, (th - 1).toFloat())
            val y0 = min(fy.toInt(), max(0, th - 2))
            val y1 = min(y0 + 1, th - 1)
            val ty = fy - y0
            for (x in 0 until ow) {
                val fx = ((x + 0.5f) * inv - 0.5f).coerceIn(0f, (tw - 1).toFloat())
                val x0 = min(fx.toInt(), max(0, tw - 2))
                val x1 = min(x0 + 1, tw - 1)
                val tx = fx - x0
                val w00 = (1f - tx) * (1f - ty)
                val w10 = tx * (1f - ty)
                val w01 = (1f - tx) * ty
                val w11 = tx * ty
                val a00 = y0 * tw + x0
                val a10 = y0 * tw + x1
                val a01 = y1 * tw + x0
                val a11 = y1 * tw + x1
                val o = y * ow + x
                val run = if (runF != null) runF[o] else dn[a00] * w00 + dn[a10] * w10 + dn[a01] * w01 + dn[a11] * w11
                val grade = up[a00] * w00 + up[a10] * w10 + up[a01] * w01 + up[a11] * w11
                val slow = sl[a00] * w00 + sl[a10] * w10 + sl[a01] * w01 + sl[a11] * w11
                // st = 0.60 for no traffic .. 0.92 for a busy run: below about 0.74 it is a trace of a
                // few passes, which gets some metres added (it disappears from the far view first)
                val a = st[a00] * w00 + st[a10] * w10 + st[a01] * w01 + st[a11] * w11
                val low = ((0.76f - a) / 0.08f).coerceIn(0f, 1f) * LOW_TRAFFIC_EXTRA_M
                val c = if (fineCentre) centre[o] else centre[a00] * w00 + centre[a10] * w10 + centre[a01] * w01 + centre[a11] * w11
                val q4 = x * 4
                px[q4] = (run * runK + 0.5f).coerceAtMost(255f).toInt().toByte()
                px[q4 + 1] = (gradeCode(grade) * 255f + 0.5f).toInt().toByte()
                px[q4 + 2] = (slow * slowK + 0.5f).coerceAtMost(255f).toInt().toByte()
                px[q4 + 3] = ((c + low) * centreK + 0.5f).coerceIn(0f, 255f).toInt().toByte()
            }
            out.put(px)
        }
        out.position(0)
        return out
    }

    /** Above this many texels the centre lines are computed on the coarse grid (memory). */
    private const val MAX_FINE_CENTRE_TEXELS = 1_100_000L

    /** Metres that map to 1.0 in the A channel of the piste texture. */
    const val CENTRE_RANGE_M = 63.75f
    /** Added to the centre distance of a run with only a few passes (it disappears from the far view first). */
    private const val LOW_TRAFFIC_EXTRA_M = 16f

    /**
     * Distance (metres) of every texel to the centre line of the run it lies in (meaningless outside
     * the runs, where the run field cuts everything anyway).
     *
     * It is "half the local width of the run" minus "distance to the edge of the run", both smooth
     * fields: the distance to the edge is a chamfer transform of the run mask, the local half width is
     * its maximum over a small neighbourhood (which is the value on the centre line), and both get
     * the same smoothing. A band "centre distance < w" is therefore an even ribbon of width 2 w along
     * the middle of every run, however wide the run is, with edges as smooth as the run's own.
     */
    private fun centreDistance(run: FloatArray, nx: Int, ny: Int, cellM: Float): FloatArray {
        val n = nx * ny
        val edge = edgeDistance(run, nx, ny, cellM)
        // local half width: maximum over a neighbourhood of about 15 m (separable)
        val tmp = FloatArray(n)
        val half = FloatArray(n)
        val r = (CENTRE_REACH_M / cellM + 0.5f).toInt().coerceIn(1, 3)
        for (y in 0 until ny) {
            val row = y * nx
            for (x in 0 until nx) {
                var m = 0f
                for (q in max(0, x - r)..min(nx - 1, x + r)) if (edge[row + q] > m) m = edge[row + q]
                tmp[row + x] = m
            }
        }
        for (y in 0 until ny) {
            val y0 = max(0, y - r)
            val y1 = min(ny - 1, y + r)
            for (x in 0 until nx) {
                var m = 0f
                for (q in y0..y1) if (tmp[q * nx + x] > m) m = tmp[q * nx + x]
                half[y * nx + x] = m
            }
        }
        // the same smoothing for both, about 9 m wide whatever the cell size
        val k = CENTRE_SMOOTH_M / cellM
        val passes = (2f * k * k + 0.5f).toInt().coerceIn(2, 6)
        for (p in 0 until passes) {
            blur(edge, tmp, nx, ny)
            blur(half, tmp, nx, ny)
        }
        // (smoothing a tent lowers its top by about 0.56 cells per square root of a pass: take that
        // off, so that the centre line is 0)
        val bias = 0.56f * sqrt(passes.toFloat()) * cellM
        for (i in 0 until n) half[i] = (half[i] - edge[i] - bias).coerceIn(0f, CENTRE_RANGE_M)
        return half
    }

    /** Distance (metres) from every cell inside a run to the edge of the run; 0 outside. */
    private fun edgeDistance(run: FloatArray, nx: Int, ny: Int, cellM: Float): FloatArray {
        val n = nx * ny
        val d = IntArray(n)
        for (i in 0 until n) d[i] = if (run[i] >= RUN_EDGE) FAR else 0
        chamfer(d, nx, ny)
        val k = cellM / 3f
        val edge = FloatArray(n)
        for (i in 0 until n) {
            // (the mask is a threshold of a smooth field: how far the field is above the threshold
            // places the edge inside the cell, which takes the staircase out of the distance)
            edge[i] = if (d[i] == 0) 0f else min(CENTRE_RANGE_M, d[i] * k + ((run[i] - RUN_EDGE) / RUN_EDGE).coerceIn(0f, 1f) * cellM * 0.5f)
        }
        return edge
    }

    private const val CENTRE_REACH_M = 15f
    private const val CENTRE_SMOOTH_M = 8.6f

    // ------------------------------------------------------------------ lifts

    private val CABLE_R = MapPalette.LIFT[0]
    private val CABLE_G = MapPalette.LIFT[1]
    private val CABLE_B = MapPalette.LIFT[2]
    private const val STEEL_R = 0.27f
    private const val STEEL_G = 0.31f
    private const val STEEL_B = 0.39f
    /** Half the distance between the uphill and the downhill cable. */
    const val CABLE_HALF_GAP = 2.4f
    private const val PYLON_EVERY = 5
    private const val LIFT_STRAIGHT_M = 35f

    /**
     * A lift as ribbons: two cables hung from pylon to pylon (about every 100 m, [CABLE_M] above the
     * snow, with a little sag in every span), the pylons with their cross-arms and two end stations.
     */
    private fun liftGeometry(b: RibbonBuilder, raw: FloatArray, surface: TerrainSurface): FloatArray? {
        val p = straighten(raw)
        val n = p.size / 3
        if (n < 2) return null
        // resample the polyline every ~20 m
        var len = 0f
        for (i in 1 until n) len += hypot(p[i * 3] - p[i * 3 - 3], p[i * 3 + 1] - p[i * 3 - 2])
        if (len < 1f) return null
        val m = max(2, min(1500, (len / 20f).toInt() + 1))
        val xs = FloatArray(m)
        val ys = FloatArray(m)
        var seg = 1
        var acc = 0f
        var segLen = hypot(p[3] - p[0], p[4] - p[1])
        for (k in 0 until m) {
            val target = len * k / (m - 1)
            while (seg < n - 1 && acc + segLen < target) {
                acc += segLen
                seg++
                segLen = hypot(p[seg * 3] - p[seg * 3 - 3], p[seg * 3 + 1] - p[seg * 3 - 2])
            }
            val t = if (segLen > 1e-3f) ((target - acc) / segLen).coerceIn(0f, 1f) else 0f
            xs[k] = p[seg * 3 - 3] + (p[seg * 3] - p[seg * 3 - 3]) * t
            ys[k] = p[seg * 3 - 2] + (p[seg * 3 + 1] - p[seg * 3 - 2]) * t
        }
        val gs = FloatArray(m)
        for (k in 0 until m) gs[k] = surface.sampleAny(xs[k], ys[k])
        // sideways unit vector per sample (for the two cables and the cross-arms)
        val sx = FloatArray(m)
        val sy = FloatArray(m)
        for (k in 0 until m) {
            val a = max(0, k - 1)
            val c = min(m - 1, k + 1)
            val dx = xs[c] - xs[a]
            val dy = ys[c] - ys[a]
            val l = max(1e-3f, hypot(dx, dy))
            sx[k] = dy / l
            sy[k] = -dx / l
        }
        // support height: the ground smoothed along the line (a cable does not follow every bump)
        val top = FloatArray(m)
        for (k in 0 until m) {
            var sum = 0f
            var cnt = 0
            for (j in max(0, k - 3)..min(m - 1, k + 3)) {
                sum += gs[j]
                cnt++
            }
            top[k] = max(sum / cnt, gs[k] - 2f) + CABLE_M
        }
        // cable height: straight from support to support, sagging in between, never into the snow
        val cz = FloatArray(m)
        var s0 = 0
        while (s0 < m - 1) {
            var s1 = s0 + PYLON_EVERY
            if (s1 > m - 1 - 3) s1 = m - 1
            val span = (s1 - s0) * len / (m - 1)
            val sag = min(1.4f, 0.012f * span)
            for (k in s0..s1) {
                val t = (k - s0).toFloat() / (s1 - s0)
                val z = top[s0] + (top[s1] - top[s0]) * t - sag * 4f * t * (1f - t)
                cz[k] = max(z, gs[k] + 4f)
            }
            if (s0 > 0) {
                // pylon with its cross-arm
                val e = CABLE_HALF_GAP + 0.5f
                b.seg(xs[s0], ys[s0], gs[s0] - 0.5f, xs[s0], ys[s0], cz[s0] + 0.6f, 1.15f, STEEL_R, STEEL_G, STEEL_B)
                b.seg(
                    xs[s0] - sx[s0] * e, ys[s0] - sy[s0] * e, cz[s0] + 0.35f,
                    xs[s0] + sx[s0] * e, ys[s0] + sy[s0] * e, cz[s0] + 0.35f,
                    0.9f, STEEL_R, STEEL_G, STEEL_B,
                )
            }
            s0 = s1
        }
        for (side in 0 until 2) {
            val o = if (side == 0) -CABLE_HALF_GAP else CABLE_HALF_GAP
            for (k in 1 until m) {
                b.seg(
                    xs[k - 1] + sx[k - 1] * o, ys[k - 1] + sy[k - 1] * o, cz[k - 1],
                    xs[k] + sx[k] * o, ys[k] + sy[k] * o, cz[k],
                    1f, CABLE_R, CABLE_G, CABLE_B,
                )
            }
        }
        station(b, xs[0], ys[0], gs[0], cz[0], sx[0], sy[0])
        station(b, xs[m - 1], ys[m - 1], gs[m - 1], cz[m - 1], sx[m - 1], sy[m - 1])
        val line = FloatArray(m * 3)
        for (k in 0 until m) {
            line[k * 3] = xs[k]; line[k * 3 + 1] = ys[k]; line[k * 3 + 2] = cz[k]
        }
        return line
    }

    /**
     * A real lift runs dead straight from station to station (rarely with one bend at a mid station);
     * the recorded rides wander with the GPS noise. Keeps only the points that leave the straight line
     * by more than [LIFT_STRAIGHT_M] (Douglas-Peucker), so the cable is drawn as a few straight legs.
     */
    private fun straighten(p: FloatArray): FloatArray {
        val n = p.size / 3
        if (n <= 2) return p
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = IntArray(2 * n + 2)
        var sp = 0
        stack[sp++] = 0
        stack[sp++] = n - 1
        while (sp > 0) {
            val hi = stack[--sp]
            val lo = stack[--sp]
            if (hi - lo < 2) continue
            val ax = p[lo * 3]
            val ay = p[lo * 3 + 1]
            val dx = p[hi * 3] - ax
            val dy = p[hi * 3 + 1] - ay
            val len2 = dx * dx + dy * dy
            var worst = -1f
            var at = -1
            for (i in lo + 1 until hi) {
                val ex = p[i * 3] - ax
                val ey = p[i * 3 + 1] - ay
                val t = if (len2 > 1e-6f) ((ex * dx + ey * dy) / len2).coerceIn(0f, 1f) else 0f
                val qx = ex - dx * t
                val qy = ey - dy * t
                val d = qx * qx + qy * qy
                if (d > worst) {
                    worst = d
                    at = i
                }
            }
            if (at >= 0 && worst > LIFT_STRAIGHT_M * LIFT_STRAIGHT_M) {
                keep[at] = true
                stack[sp++] = lo
                stack[sp++] = at
                stack[sp++] = at
                stack[sp++] = hi
            }
        }
        var m = 0
        for (k in keep) if (k) m++
        val out = FloatArray(m * 3)
        var j = 0
        for (i in 0 until n) {
            if (!keep[i]) continue
            out[j++] = p[i * 3]
            out[j++] = p[i * 3 + 1]
            out[j++] = p[i * 3 + 2]
        }
        return out
    }

    /** End station: a portal frame across the line that carries both cables, on four legs. */
    private fun station(b: RibbonBuilder, x: Float, y: Float, gz: Float, cz: Float, sx: Float, sy: Float) {
        val w = CABLE_HALF_GAP + 1.6f
        // along-the-line unit vector
        val ax = -sy
        val ay = sx
        val r = 0.95f
        val g = 0.62f
        val bl = 0.05f
        for (i in 0 until 4) {
            val u = if (i < 2) -w else w
            val a = if (i % 2 == 0) -3.5f else 3.5f
            b.seg(x + sx * u + ax * a, y + sy * u + ay * a, gz - 0.5f, x + sx * u, y + sy * u, cz + 0.3f, 1.2f, r, g, bl)
        }
        b.seg(x - sx * w, y - sy * w, cz + 0.3f, x + sx * w, y + sy * w, cz + 0.3f, 1.3f, r, g, bl)
    }
}

/**
 * Line segments that are drawn as screen-space ribbons (constant width in pixels, dark outline):
 * six vertices per segment, each = this end (x, y, true z), the other end (x, y, true z),
 * side (-1 / +1, already flipped for the far end), across (-1 / +1 over the width of the ribbon),
 * width factor, r, g, b.
 */
internal class RibbonBuilder(initialFloats: Int = 2048) {
    var data = FloatArray(max(STRIDE * 6, initialFloats))
        private set
    var size = 0
        private set

    fun seg(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, width: Float, r: Float, g: Float, b: Float) {
        if (size + STRIDE * 6 > data.size) data = data.copyOf(max(data.size * 2, size + STRIDE * 6))
        v(ax, ay, az, bx, by, bz, -1f, -1f, width, r, g, b)
        v(ax, ay, az, bx, by, bz, 1f, 1f, width, r, g, b)
        v(bx, by, bz, ax, ay, az, 1f, -1f, width, r, g, b)
        v(bx, by, bz, ax, ay, az, 1f, -1f, width, r, g, b)
        v(ax, ay, az, bx, by, bz, 1f, 1f, width, r, g, b)
        v(bx, by, bz, ax, ay, az, -1f, 1f, width, r, g, b)
    }

    /**
     * One piece of a CONTINUOUS ribbon: the two ends are cut across the given tangents (ta at a, tb at
     * b, both pointing along the ribbon) instead of across the piece itself, so two neighbours that
     * pass the same tangent at their common point meet exactly - no notch on the outside of a bend and
     * no outline crossing the inside. Each end has its own colour (a gradient along the ribbon).
     */
    fun joined(
        ax: Float, ay: Float, az: Float, tax: Float, tay: Float, taz: Float, ar: Float, ag: Float, ab: Float,
        bx: Float, by: Float, bz: Float, tbx: Float, tby: Float, tbz: Float, br: Float, bg: Float, bb: Float,
        width: Float,
    ) {
        if (size + STRIDE * 6 > data.size) data = data.copyOf(max(data.size * 2, size + STRIDE * 6))
        val ox = ax + tax; val oy = ay + tay; val oz = az + taz
        val px = bx - tbx; val py = by - tby; val pz = bz - tbz
        v(ax, ay, az, ox, oy, oz, -1f, -1f, width, ar, ag, ab)
        v(ax, ay, az, ox, oy, oz, 1f, 1f, width, ar, ag, ab)
        v(bx, by, bz, px, py, pz, 1f, -1f, width, br, bg, bb)
        v(bx, by, bz, px, py, pz, 1f, -1f, width, br, bg, bb)
        v(ax, ay, az, ox, oy, oz, 1f, 1f, width, ar, ag, ab)
        v(bx, by, bz, px, py, pz, -1f, 1f, width, br, bg, bb)
    }

    /** [side] = which way to push the vertex (seen from this end), [across] = the same for the whole ribbon. */
    private fun v(
        x: Float, y: Float, z: Float, ox: Float, oy: Float, oz: Float,
        side: Float, across: Float, width: Float, r: Float, g: Float, b: Float,
    ) {
        val d = data
        var i = size
        d[i++] = x; d[i++] = y; d[i++] = z
        d[i++] = ox; d[i++] = oy; d[i++] = oz
        d[i++] = side; d[i++] = across; d[i++] = width
        d[i++] = r; d[i++] = g; d[i++] = b
        size = i
    }

    companion object {
        const val STRIDE = 12
    }
}
