package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class EditContextTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val heights = Fixtures.heightsOf(site)

    @Test
    fun requestHasSiteMetresOnly() {
        val c = EditContext(focus = Pt(-1308.4, 1259.5), me = Pt(-1200.0, 1100.49), spanM = 612.7, headingDeg = 35.5,
            selected = "lift:b3")
        val j = c.requestJson()
        assertEquals(listOf("heading_deg", "span_m", "center", "finger", "me", "selected", "profile"), j.keys.toList())
        assertEquals(listOf(-1308L, 1260L), j["finger"])
        assertEquals(listOf(-1308L, 1260L), j["center"])
        assertEquals(listOf(-1200L, 1100L), j["me"])
        assertEquals(613L, j["span_m"])
        assertEquals(36L, j["heading_deg"])
        assertEquals("phone", j["profile"])
        val text = DocJson.stringify(
            EditRequest(site, 1, "x", c, "p-1", emptyList()).json(),
        )
        for (bad in listOf("_ll", "lat", "lon", "gps")) assertFalse("$bad in $text", text.contains(bad))
        assertEquals(listOf("heading_deg", "span_m", "profile"), EditContext().requestJson().keys.toList())
    }

    @Test
    fun docCtxMirrorsTheRequest() {
        val c = EditContext(focus = Pt(-1308.4, 1259.5), me = null, spanM = 600.0)
        val d = c.docCtx(ops, base, heights, emptyList())
        assertEquals(Pt(-1308.0, 1260.0), d.finger)
        assertNull(d.me)
        assertNull(d.focusPoint)
        assertEquals(600.0, d.spanM, 0.0)
        assertEquals("phone", d.profile)
        assertEquals("lift:b3", d.fingerCandidates.first())
        assertEquals(emptyList<String>(), EditContext().docCtx(ops, base, heights, emptyList()).fingerCandidates)
    }

    /** The same candidates and focus point as tools/ai/context.py (differential, skipped without Python). */
    @Test
    fun candidatesAndFocusPointMatchContextPy() {
        assumeNotNull(Py.exe)
        assumeTrue(Fixtures.file("tools/ai/context.py") != null)
        val points = listOf(listOf(-1308, 1259), listOf(-1991, 1586), listOf(-3000, 3200), listOf(-2043, 1613), listOf(-1760, 1520), listOf(0, 0)) +
            (-4200..0 step 600).flatMap { e -> (600..4800 step 600).map { n -> listOf(e, n) } }
        // a -c wrapper rather than context.py's JSON argument: Windows command lines mangle embedded quotes
        val wrap = "import sys, json; sys.path.insert(0, 'tools/ai'); sys.path.insert(0, 'tools/sitedoc'); import ops, context; " +
            "s = sys.argv[1]; d = ops.load_doc(s); v = [int(x) for x in sys.argv[2:]]; " +
            "print(json.dumps([context.build(s, d, {'finger': [v[i], v[i + 1]], 'span_m': 600})[1]['finger_candidates'] for i in range(0, len(v), 2)]))"
        val (c0, o0, e0) = Py.run("-c", wrap, site, *points.flatten().map { it.toString() }.toTypedArray())
        assertEquals(e0, 0, c0)
        val all = DocJson.parse(o0.trim()) as List<*>
        points.forEachIndexed { k, p ->
            val want = (all[k] as List<*>).map { it as String }
            val got = EditContext.candidates(ops, base, heights, Pt(p[0].toDouble(), p[1].toDouble()))
            assertEquals("candidates at $p", want, got)
        }
        val ids = listOf("lift:b3", "lift:a1", "run:1", "place:alpenhaus")
        val script = "import sys, json; sys.path.insert(0, 'tools/sitedoc'); import ops; s = sys.argv[1]; d = ops.load_doc(s); " +
            "H = ops.load_heights(s); print(json.dumps([[ops.rnd(v) for v in ops.obj_point(d['objects'][i], H)] for i in sys.argv[2:]]))"
        val (code, out, err) = Py.run("-c", script, site, *ids.toTypedArray())
        assertEquals(err, 0, code)
        val want = DocJson.parse(out.trim()) as List<*>
        ids.forEachIndexed { k, id ->
            val fp = EditContext.focusPoint(ops, base, heights, listOf("u:missing", id))!!
            val w = want[k] as List<*>
            assertEquals(id, listOf((w[0] as Number).toDouble(), (w[1] as Number).toDouble()), listOf(fp.e, fp.n))
        }
    }
}
