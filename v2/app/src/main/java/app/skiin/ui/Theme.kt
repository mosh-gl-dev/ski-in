package app.skiin.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** The colours of the design canvas. Screens take colours from here only. */
object Ink {
    val Bg = Color(0xFF0A1120)
    val Surface = Color(0xFF121B2E)
    val Primary = Color(0xFF5CC6FA)
    val Amber = Color(0xFFFFB84D)
    val Text = Color(0xFFEAF0FA)
    val Dim = Color(0xFF93A3BF)
    val Good = Color(0xFF4CD08A)
    val Bad = Color(0xFFFF6B6B)
    val PisteBlue = Color(0xFF226EDB)
    val PisteRed = Color(0xFFDC2F38)
    val PisteBlack = Color(0xFFE6EAF2)
    val Lift = Color(0xFFFAB02E)
    val Snow = Color(0xFF18233A)
}

@Composable
fun SkiInTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Ink.Primary,
        onPrimary = Ink.Bg,
        background = Ink.Bg,
        onBackground = Ink.Text,
        surface = Ink.Surface,
        onSurface = Ink.Text,
        surfaceVariant = Ink.Surface,
        onSurfaceVariant = Ink.Dim,
        secondary = Ink.Amber,
        error = Ink.Bad,
    )
    MaterialTheme(colorScheme = colors) {
        // Hebrew first: the layout is right-to-left until the language setting exists
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
    }
}
