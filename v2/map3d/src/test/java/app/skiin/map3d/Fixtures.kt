package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocParser
import java.io.File
import java.util.Base64
import kotlin.math.cos
import kotlin.math.sin

/** Test data: a made-up mountain that is always there, and the real Ischgl files when the repo has them. */
object Fixtures {
    const val SITE = "3e67d6a45d39"

    /** A rolling made-up mountain range on a 100 m grid, 12 km square, written and read back as a heights file. */
    val hills: Heights by lazy {
        heights { x, y -> 900 + 600 * sin(x / 900) * cos(y / 1300) + 250 * sin((x + y) / 400) + 0.05 * x }
    }

    /** A 12 km square of ground on a 100 m grid whose height at (x, y) is [h] metres, written and read back as a heights file. */
    fun heights(h: (x: Double, y: Double) -> Double): Heights {
        val n = 121
        val raw = ByteArray(n * n * 2)
        for (j in 0 until n) for (i in 0 until n) {
            val v = h(i * 100.0 - 6000, j * 100.0 - 6000).toInt()
            raw[(j * n + i) * 2] = (v and 255).toByte()
            raw[(j * n + i) * 2 + 1] = (v shr 8).toByte()
        }
        return Heights.parse(
            """{"heights":"sitedoc-heights/1","step_m":100,"e0":-6000,"n0":-6000,"nx":$n,"ny":$n,"unit":"m",""" +
                """"i16le_b64":"${Base64.getEncoder().encodeToString(raw)}"}""",
        )
    }

    /** A small made-up site on [hills]: one run of each grade, a closed one, a link and two lifts. */
    val toyDoc: SiteDoc by lazy {
        SiteDocParser.parse(
            """
            {"doc":"sitedoc/1","site":"toy","key":"toy","rev":1,"title":{"he":"הר בדיקה","en":"Toy"},
             "frame":{"origin_ll":[47.0,10.0],"r_km":3},
             "objects":{
              "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[-2000,-1500],[-1200,-900],[-300,-800],[600,-100],[900,900]]}]},
              "run:2":{"kind":"run","ref":"2","props":{"grade":"red"},"segs":[{"line":[[-1800,1500],[-900,700],[0,600],[1500,-1200]]}]},
              "run:3":{"kind":"run","ref":"3","props":{"grade":"black"},"segs":[{"line":[[2000,2000],[1500,1000],[1700,0],[1000,-1800]]}]},
              "run:4":{"kind":"run","ref":"4","props":{"grade":"red","state":"closed"},"segs":[{"line":[[-500,2000],[-400,1200],[300,300]]}]},
              "seg:a":{"kind":"seg","props":{"grade":"link"},"line":[[600,-100],[1500,-1200]]},
              "lift:a1":{"kind":"lift","ref":"A1","name":"Toybahn","he":"רכבל בדיקה","props":{"lift_kind":"bubble"},"sections":[{"line":[[-2000,-1600],[900,1000]]}]},
              "lift:b1":{"kind":"lift","ref":"B1","props":{"lift_kind":"drag"},"sections":[{"line":[[1000,-1900],[1400,-600],[2000,2100]]}]},
              "place:top":{"kind":"place","name":"Top","he":"פסגה","props":{"place_kind":"peak"},"at":[900,900]},
              "place:inn":{"kind":"place","name":"Inn","he":"מסעדה","props":{"place_kind":"food"},"at":[-300,-800]}
             }}
            """.trimIndent(),
        )
    }

    private fun repoFile(path: String): File? =
        generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.firstOrNull { it.isFile }

    /** The real Ischgl height grid and document, or null when the test runs outside the repo. */
    val ischgl: Pair<SiteDoc, Heights>? by lazy {
        val h = repoFile("data-sources/sitedocs/heights/$SITE.heights.json")
        val d = repoFile("v2/app/src/main/assets/maps/$SITE.doc.json")
        if (h == null || d == null) null else Pair(SiteDocParser.parse(d.readText()), Heights.parse(h.readText()))
    }

    /** Numbers the tests measured, for the person reading the build: build/map3d-report.txt. */
    fun report(line: String) {
        val f = File("build/map3d-report.txt")
        f.parentFile.mkdirs()
        f.appendText(line + "\n")
    }
}
