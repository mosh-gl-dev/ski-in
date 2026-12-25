package app.skiin.map

import androidx.compose.ui.graphics.toArgb
import app.skiin.map3d.MapColors
import app.skiin.ui.Ink
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The 3D map is a library that cannot see the app's theme, so it holds its own copy of the design colours it
 * draws with. This test is what keeps the copy equal to [Ink]: changing a colour in one place only fails here.
 */
class PaletteTest {
    @Test
    fun the3dMapDrawsWithTheColoursOfTheTheme() {
        val pairs = listOf(
            MapColors.PISTE_BLUE to Ink.PisteBlue, MapColors.PISTE_RED to Ink.PisteRed,
            MapColors.PISTE_BLACK_CORE to Ink.PisteBlackCore, MapColors.PISTE_BLACK_EDGE to Ink.PisteBlack,
            MapColors.LINK to Ink.Dim, MapColors.LIFT to Ink.Lift, MapColors.BG to Ink.Bg, MapColors.SURFACE to Ink.Surface,
            MapColors.TEXT to Ink.Text, MapColors.DIM to Ink.Dim, MapColors.PRIMARY to Ink.Primary, MapColors.AMBER to Ink.Amber,
            MapColors.WHITE to Ink.SnowLight, MapColors.STATION_WALL to Ink.StationWall,
        )
        for ((map, ink) in pairs) assertEquals(Integer.toHexString(ink.toArgb()), Integer.toHexString(map))
    }
}
