package app.skiin.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import app.cash.paparazzi.detectEnvironment
import app.skiin.ui.Bars
import app.skiin.ui.Ink
import app.skiin.ui.LocalBars
import app.skiin.ui.SkiInTheme
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** Writes every frame as <name>.png into the folder of skiin.shots, like shots/ScreenShots (built by reflection for the same reason). */
private fun toFolder(): SnapshotHandler {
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

/** The notifications screen in its three looks, for the eye (nothing is compared): it has no design board yet. */
class NotificationShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            screenWidth = 780, screenHeight = 1688, xdpi = 320, ydpi = 320, density = Density.XHIGH, softButtons = false,
        ),
        supportsRtl = true,
        environment = detectEnvironment().copy(compileSdkVersion = 34),
        snapshotHandler = toFolder(),
    )

    private fun shoot(name: String, on: Set<NoteSwitch>, f: NoteFacts) = paparazzi.snapshot(name) {
        SkiInTheme {
            CompositionLocalProvider(LocalBars provides Bars(44.dp, 12.dp)) {
                Box(Modifier.fillMaxSize().background(Ink.Bg)) { NotificationsScreen({ it in on }, f, NoteActions()) }
            }
        }
    }

    @Test
    fun notifications() {
        shoot("Notifications", NoteSwitch.entries.toSet(), NoteFacts())
        shoot("Notifications-channel-off", NoteSwitch.entries.toSet() - NoteSwitch.Maps, NoteFacts(blocked = setOf(NoteSwitch.Questions)))
        shoot("Notifications-no-permission", NoteSwitch.entries.toSet() - NoteSwitch.Partners, NoteFacts(permission = false))
    }
}
