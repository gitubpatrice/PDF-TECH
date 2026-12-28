package com.pdftech.pdf_tech

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import com.pdftech.pdf_tech.startup.LegacyStartup
import com.pdftech.pdf_tech.ui.navigation.AppNavigation
import com.pdftech.pdf_tech.ui.theme.PdfTechTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * La seule activité, et le point d'entrée du lanceur. Son nom complet est celui de la 1.13.7 (D-014) : le lanceur retient
 * l'icône épinglée par ce nom.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var settings: SettingsStore

    @Inject
    lateinit var legacy: LegacyStartup

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepUntilThemeIsKnown(splash)
        setContent {
            // Suivi, pas lu une fois : il change dès qu'on le choisit, ou qu'une reprise lente finit.
            val chosen by settings.settings.collectAsStateWithLifecycle()
            val isDark = isDark(chosen?.theme)
            BarsOf(isDark)
            PdfTechTheme(isDark) { AppNavigation() }
        }
    }

    /**
     * L'écran de démarrage attend la reprise de la 1.x et la lecture des réglages, pour ne pas s'ouvrir dans un thème puis
     * dans un autre ; [SPLASH_MILLIS] au plus : passé ce délai, le thème suivra (D-065, E3).
     */
    private fun keepUntilThemeIsKnown(splash: SplashScreen) {
        var isKnown = false
        splash.setKeepOnScreenCondition { !isKnown }
        lifecycleScope.launch {
            withTimeoutOrNull(SPLASH_MILLIS) {
                legacy.awaitTakeover()
                loadOrFailure { settings.awaitWritten() }
            }
            isKnown = true
        }
    }

    /** Les icônes des barres suivent le thème de l'appli : laissées au système, elles seraient noires sur un écran noir. */
    @Composable
    private fun BarsOf(isDark: Boolean) = LaunchedEffect(isDark) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark },
            navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { isDark },
        )
    }

    private companion object {
        const val SPLASH_MILLIS = 2_000L

        /** Les voiles d'`enableEdgeToEdge`, qu'il garde pour lui : sous des boutons de navigation, avant Android 10. */
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}

@Composable
private fun isDark(chosen: ThemeChoice?): Boolean = when (chosen) {
    null, ThemeChoice.System -> isSystemInDarkTheme()
    ThemeChoice.Light -> false
    ThemeChoice.Dark -> true
}
