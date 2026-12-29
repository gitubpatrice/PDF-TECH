package com.pdftech.pdf_tech.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.common.ToolNavigation
import com.pdftech.pdf_tech.ui.document.DocumentScreen
import com.pdftech.pdf_tech.ui.home.HomeScreen
import com.pdftech.pdf_tech.ui.legacy.LegacyScreen
import com.pdftech.pdf_tech.ui.tools.rotate.RotateScreen

private const val HOME = "home"
private const val LEGACY = "legacy"
private const val DOCUMENT = "document"

/** La route d'un outil, tirée du catalogue : aucune n'est écrite à la main. */
private val ToolCatalog.route: String get() = "tool/$name"

/** Tous les écrans de l'appli. */
@Composable
fun AppNavigation() {
    val controller = rememberNavController()
    NavHost(controller, startDestination = HOME) {
        screen(controller, HOME) {
            HomeScreen(
                onOpenTool = { open(it.route) },
                onOpenDocument = { open(routeTo(DOCUMENT, it)) },
                onOpenLegacy = { open(LEGACY) },
            )
        }
        screen(controller, LEGACY) { LegacyScreen(onBack = ::back) }
        screen(controller, takingDocument(DOCUMENT), listOf(documentArgument)) {
            DocumentScreen(onOpenTool = { tool, document -> open(routeTo(tool.route, document)) }, onBack = ::back)
        }
        ToolCatalog.entries.forEach { tool ->
            screen(controller, takingDocument(tool.route), listOf(documentArgument)) {
                ToolScreen(tool, ToolNavigation(onBack = ::back, onOpen = { open(routeTo(DOCUMENT, it)) }))
            }
        }
    }
}

/** L'écran de [tool] : sans branche `else`, un outil du catalogue sans écran ne compile pas. */
@Composable
private fun ToolScreen(tool: ToolCatalog, navigation: ToolNavigation) = when (tool) {
    ToolCatalog.Rotate -> RotateScreen(navigation)
}
