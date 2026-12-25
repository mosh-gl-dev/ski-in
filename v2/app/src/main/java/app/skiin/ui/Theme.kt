package app.skiin.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import app.skiin.R

/** The colours of the design canvas. Screens take colours from here only. */
object Ink {
    val Bg = Color(0xFF0A1120)
    val Surface = Color(0xFF121B2E)
    /** A raised surface: the current card, the group strip, a calm status strip. */
    val SurfaceHi = Color(0xFF1A2640)
    /** The hairline round a card and between rows. */
    val Line = Color(0xFF1E2A45)
    /** A stronger outline: round buttons, idle step dots, the progress track. */
    val LineHi = Color(0xFF2C3B5E)
    val Chip = Color(0xFF233253)
    val NavBar = Color(0xFF0C1424)

    val Primary = Color(0xFF5CC6FA)
    val OnPrimary = Color(0xFF032338)
    val PrimarySoft = Color(0xFF123A5B)
    val PrimaryText = Color(0xFFCFEBFF)

    val Text = Color(0xFFEAF0FA)
    val Dim = Color(0xFF93A3BF)

    val Good = Color(0xFF4ADE80)
    val GoodSoft = Color(0xFF12352A)
    val GoodText = Color(0xFFB9F5CF)

    val Amber = Color(0xFFFFB84D)
    val AmberSoft = Color(0xFF3A2D12)
    val Warn = Color(0xFFFFC24A)
    val OnWarn = Color(0xFF3B2500)

    val Bad = Color(0xFFFF6B6B)
    val BadSoft = Color(0xFF3D1B22)

    val PisteBlue = Color(0xFF226EDB)
    val PisteRed = Color(0xFFDC2F38)
    /** A black run on the dark map and its outline on snow; [PisteBlackCore] is its dark inside (3D map, route line, leg disc). */
    val PisteBlack = Color(0xFFE6EAF2)
    val PisteBlackCore = Color(0xFF10141E)
    val Lift = Color(0xFFFAB02E)
    val Snow = Color(0xFF18233A)

    // the illustrations
    val SkyTop = Color(0xFF0F1B36)
    val SkyMid = Color(0xFF16284C)
    val SkyLow = Color(0xFF1C3A66)
    val IconSkyTop = Color(0xFF0D1833)
    val IconSkyMid = Color(0xFF183058)
    val IconSkyLow = Color(0xFF24508A)
    val Star = Color(0xFFFFFFFF)
    val Ridge = Color(0xFF27426F)
    val IconRidge = Color(0xFF2B4A7C)
    val SnowLight = Color(0xFFFFFFFF)
    val SnowShade = Color(0xFFC3D2EC)
    val IconSnowShade = Color(0xFFC9D6EE)
    val RockShade = Color(0xFF3E5E9A)
    val Glow = Color(0xFF3E78C8)
    val FriendViolet = Color(0xFF8B5CF6)
    val FriendGreen = Color(0xFF2E9E6B)
    // the made-up friends of the preview data: skin and a pink helmet. A person's own colours will be data.
    val SkinLight = Color(0xFFF3CDAE)
    val SkinMid = Color(0xFFE8B58F)
    val SkinDark = Color(0xFFB97F57)
    val FriendPink = Color(0xFFF6A6C8)
    /** The walls of a lift station on the 3D map. */
    val StationWall = Color(0xFFDCE2EE)
    /** A rest on the day's time line. */
    val Rest = Color(0xFF33466B)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun heebo(w: Int) = Font(
    R.font.heebo, weight = FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w)),
)

/** Heebo, the typeface of the design (SIL Open Font Licence, res/raw/heebo_ofl.txt). One variable file, five weights. */
val Heebo = FontFamily(heebo(400), heebo(500), heebo(700), heebo(800), heebo(900))

@Composable
fun SkiInTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Ink.Primary,
        onPrimary = Ink.OnPrimary,
        background = Ink.Bg,
        onBackground = Ink.Text,
        surface = Ink.Surface,
        onSurface = Ink.Text,
        surfaceVariant = Ink.Surface,
        onSurfaceVariant = Ink.Dim,
        secondary = Ink.Amber,
        error = Ink.Bad,
    )
    val base = Typography()
    fun TextStyle.h() = copy(fontFamily = Heebo)
    val type = Typography(
        displayLarge = base.displayLarge.h(), displayMedium = base.displayMedium.h(), displaySmall = base.displaySmall.h(),
        headlineLarge = base.headlineLarge.h(), headlineMedium = base.headlineMedium.h(), headlineSmall = base.headlineSmall.h(),
        titleLarge = base.titleLarge.h(), titleMedium = base.titleMedium.h(), titleSmall = base.titleSmall.h(),
        bodyLarge = base.bodyLarge.h(), bodyMedium = base.bodyMedium.h(), bodySmall = base.bodySmall.h(),
        labelLarge = base.labelLarge.h(), labelMedium = base.labelMedium.h(), labelSmall = base.labelSmall.h(),
    )
    MaterialTheme(colorScheme = colors, typography = type) {
        // Hebrew first: the layout is right-to-left until the language setting exists
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
    }
}
