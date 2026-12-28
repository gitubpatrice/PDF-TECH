package com.pdftech.pdf_tech

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.pdftech.pdf_tech.ui.navigation.AppNavigation
import com.pdftech.pdf_tech.ui.theme.PdfTechTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * La seule activité, et le point d'entrée du lanceur. Son nom complet est celui de la 1.13.7 (D-014) : le lanceur retient
 * l'icône épinglée par ce nom.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            PdfTechTheme { AppNavigation() }
        }
    }
}
