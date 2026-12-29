package com.pdftech.pdf_tech

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import com.pdftech.pdf_tech.startup.ThemeReady
import com.pdftech.pdf_tech.ui.navigation.AppNavigation
import com.pdftech.pdf_tech.ui.navigation.ReceivedDocuments
import com.pdftech.pdf_tech.ui.navigation.forgetContent
import com.pdftech.pdf_tech.ui.navigation.isFromHistory
import com.pdftech.pdf_tech.ui.navigation.receivedDocument
import com.pdftech.pdf_tech.ui.theme.PdfTechTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * La seule activité, où entrent le lanceur et les autres applis. Son nom complet est celui de la 1.13.7 (D-014) : le lanceur
 * retient l'icône épinglée par ce nom.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var settings: SettingsStore

    @Inject
    lateinit var themeReady: ThemeReady

    private val received: ReceivedDocuments by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Un Intent ne sert qu'une fois : recréée, ou rouverte depuis les applis récentes, l'activité reçoit encore le même.
        if (savedInstanceState == null && !intent.isFromHistory) received.receive(intent.receivedDocument(), isAtLaunch = true)
        intent.forgetContent()
        keepUntilThemeIsKnown(splash)
        setContent {
            // Suivi, pas lu une fois : il change dès qu'on le choisit, ou qu'une reprise lente finit.
            val chosen by settings.settings.collectAsStateWithLifecycle()
            val isDark = isDark(chosen?.theme)
            BarsOf(isDark)
            val document by received.waiting.collectAsStateWithLifecycle()
            PdfTechTheme(isDark) { AppNavigation(document, onReceivedOpened = received::opened) }
        }
    }

    /** Un document reçu pendant que l'appli est ouverte. */
    override fun onNewIntent(intent: Intent) {
        received.receive(intent.receivedDocument(), isAtLaunch = false)
        intent.forgetContent()
        super.onNewIntent(intent)
    }

    private fun keepUntilThemeIsKnown(splash: SplashScreen) {
        var isKnown = false
        splash.setKeepOnScreenCondition { !isKnown }
        lifecycleScope.launch {
            themeReady.await()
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
