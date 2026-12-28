package com.pdftech.pdf_tech.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight

/** Les titres en demi-gras, comme les autres applis du portefeuille ; le reste est l'échelle de Material. */
private val AppTypography = with(Typography()) { copy(titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold)) }

/** Le thème de l'appli, sombre si [isDark]. */
@Composable
fun PdfTechTheme(isDark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isDark) DarkColors else LightColors,
    typography = AppTypography,
) {
    // La fenêtre, derrière, suit le système : entre deux écrans, elle se verrait sous un thème choisi.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
}
