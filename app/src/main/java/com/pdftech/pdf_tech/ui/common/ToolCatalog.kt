package com.pdftech.pdf_tech.ui.common

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.ui.graphics.vector.ImageVector
import com.pdftech.pdf_tech.R

/**
 * Les outils de l'appli, câblés et rien d'autre (D-063, F2) : l'accueil et la navigation en découlent, un outil promis
 * mais sans écran ne compile pas (les défauts A-01 à A-04 de la 1.13.7).
 */
enum class ToolCatalog(
    @param:StringRes val title: Int,
    @param:StringRes val summary: Int,
    /** Le verbe de son bouton principal. */
    @param:StringRes val action: Int,
    val icon: ImageVector,
) {
    Rotate(R.string.tool_rotate_title, R.string.tool_rotate_summary, R.string.tool_rotate_action, Icons.Outlined.RotateRight),
}
