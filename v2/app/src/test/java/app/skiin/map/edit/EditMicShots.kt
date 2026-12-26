package app.skiin.map.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import app.cash.paparazzi.detectEnvironment
import app.skiin.core.sitedoc.ops.edit.Unreach
import app.skiin.ui.Ink
import app.skiin.ui.SkiInTheme
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** Writes every frame as editmic-<name>.png into the folder of the system property skiin.shots (as ScreenShots). */
private fun toShots(): SnapshotHandler {
    val dir = File(System.getProperty("skiin.shots") ?: "build/shots").apply { mkdirs() }
    val write = Class.forName("javax.imageio.ImageIO")
        .getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, File::class.java)
    val loader = SnapshotHandler::class.java.classLoader
    return Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler::class.java)) { _, method, args ->
        if (method.name != "newFrameHandler") return@newProxyInstance null
        val file = File(dir, (args[0] as Snapshot).name + ".png")
        Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler.FrameHandler::class.java)) { _, m, a ->
            if (m.name == "handle") write.invoke(null, a[0], "png", file)
            null
        }
    } as SnapshotHandler
}

/** Every state of the edit microphone over an empty map, 390 x 844 dp at 2x. For looking at; nothing is compared. */
class EditMicShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            screenWidth = 780, screenHeight = 1688, xdpi = 320, ydpi = 320, density = Density.XHIGH, softButtons = false,
        ),
        supportsRtl = true,
        environment = detectEnvironment().copy(compileSdkVersion = 34),
        snapshotHandler = toShots(),
    )

    private fun shoot(
        name: String, ui: MicUi, undoOpen: Boolean = false, voice: Boolean = true, draft: String = "",
        thumb: androidx.compose.ui.graphics.ImageBitmap? = null,
    ) =
        paparazzi.snapshot("editmic-$name") {
            SkiInTheme {
                Box(Modifier.fillMaxSize().background(Ink.Snow)) {
                    EditMicContent(ui, undoOpen, voice, MicActions(), draft = draft, photoThumb = thumb)
                }
            }
        }

    @Test
    fun states() {
        shoot("1-idle", MicUi.Idle)
        shoot("2-loading", MicUi.Loading)
        shoot("3-off", MicUi.Off(EditTexts.NO_RULES))
        shoot("4-typing", MicUi.Typing(), draft = "הרכבל הזה סגור")
        shoot("5-no-recognizer", MicUi.Typing(noteHe = EditTexts.NO_RECOGNIZER), voice = false)
        shoot(
            "6-ask", MicUi.Typing(
                askHe = "לאיזה רכבל התכוונת?",
                options = listOf(MicOption("lift:b3", "B3 Idjochbahn"), MicOption("lift:a1", "A1 Silvrettabahn"), MicOption("lift:b10", "B10")),
                askedSay = "תסגור את הרכבל",
            ),
        )
        shoot("7-thinking", MicUi.Thinking("הרכבל הזה סגור"))
        shoot(
            "8-proposal", MicUi.Proposal(
                "תקרא לרכבל הזה Idjoch Express ותצבע אותו כחול", "שיניתי את השם והצבע של B3.",
                listOf("B3 Idjochbahn ייקרא \"Idjoch Express\"", "B3 Idjochbahn: צבע כחול"),
            ),
        )
        shoot("9-saved", MicUi.Saved("השינוי נשמר במפה שלך.", listOf("B3 Idjochbahn ייסגר"), emptyList()), undoOpen = true)
        shoot("10-idle-undo", MicUi.Idle, undoOpen = true)
        shoot(
            "11-unreachable",
            MicUi.Message(EditTexts.UNREACH_TITLE, EditTexts.unreachHint(Unreach.NO_SERVER), MicTone.Bad, retry = true),
        )
        shoot("13-off-reason", MicUi.Message(EditTexts.OFF_SHORT, EditTexts.NO_RULES, MicTone.Warn))
        val board = File("../../data-sources/ai/photos/board_b3_closed.jpg").takeIf { it.isFile }?.let { f ->
            android.graphics.BitmapFactory.decodeFile(f.path)?.let {
                android.graphics.Bitmap.createScaledBitmap(it, 480, 360, true)
            }
        }
        shoot("14-photo", MicUi.Photo(), thumb = board?.asImageBitmap())
        shoot("15-photo-words", MicUi.Photo(), draft = "רק B3", thumb = board?.asImageBitmap())
        shoot("16-photo-proposal", MicUi.Proposal(EditTexts.PHOTO_SAY_SHOWN, "לפי הלוח, אסמן את B3 אידיוך כסגור.", listOf("B3 Idjochbahn ייסגר")))
        shoot("12-invalid", MicUi.Message("השינוי שהוצע לא עבר את הבדיקה בטלפון ולא הוחל.", EditTexts.codes(listOf("PROP")), MicTone.Warn))
    }
}
