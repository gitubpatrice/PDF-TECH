package com.pdftech.pdf_tech.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight

/** Les titres en demi-gras, comme les autres applis du portefeuille ; le reste est l'échelle de Material. */
private val AppTypography = with(Typography()) { copy(titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold)) }

/** Le thème de l'appli, clair ou sombre selon le système. */
@Composable
fun PdfTechTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
    typography = AppTypography,
    content = content,
)
