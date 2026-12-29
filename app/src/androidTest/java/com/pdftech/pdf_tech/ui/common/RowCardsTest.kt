package com.pdftech.pdf_tech.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.ui.theme.LightColors
import org.junit.Rule
import org.junit.Test

/** Une ligne de nos listes, telle qu'elle se peint. */
class RowCardsTest {
    @get:Rule
    val compose = createComposeRule()

    /** Peinte de la couleur de l'écran, elle ne se distinguerait plus de lui (D-071, 7). */
    @Test
    fun aRowShowsTheCardItIsIn() {
        compose.setContent {
            MaterialTheme(LightColors) { ChoiceCard("Reçus", Icons.Outlined.Folder, onOpen = {}) }
        }

        val row = compose.onNode(hasClickAction()).captureToImage().toPixelMap()

        // Loin de l'icône et du titre.
        val shown = row[row.width * 9 / 10, row.height / 2]
        assertThat(shown.toArgb()).isEqualTo(LightColors.surfaceContainerHighest.toArgb())
        assertThat(shown.toArgb()).isNotEqualTo(LightColors.background.toArgb())
    }
}
