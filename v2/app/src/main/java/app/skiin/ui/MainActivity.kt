package app.skiin.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.CompositionLocalProvider
import app.skiin.Prefs

/** The one activity. It draws behind the system bars and hands the screen to [AppShell]. */
class MainActivity : ComponentActivity() {
    private val shell: ShellState by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        setContent {
            SkiInTheme {
                val insets = WindowInsets.systemBars.asPaddingValues()
                CompositionLocalProvider(LocalBars provides Bars(insets.calculateTopPadding(), insets.calculateBottomPadding())) {
                    AppShell(shell, prefs)
                }
            }
        }
    }
}
