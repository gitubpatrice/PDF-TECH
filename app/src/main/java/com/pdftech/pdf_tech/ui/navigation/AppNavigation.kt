package com.pdftech.pdf_tech.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.home.HomeScreen
import com.pdftech.pdf_tech.ui.tools.rotate.RotateScreen

private const val HOME = "home"

/** La route d'un outil, tirée du catalogue : aucune n'est écrite à la main. */
private val ToolCatalog.route: String get() = "tool/$name"

/** Tous les écrans de l'appli. */
@Composable
fun AppNavigation() {
    val controller = rememberNavController()
    NavHost(controller, startDestination = HOME) {
        screen(controller, HOME) {
            HomeScreen(onOpenTool = { open(it.route) })
        }
        ToolCatalog.entries.forEach { tool ->
            screen(controller, tool.route) { ToolScreen(tool, onBack = ::back) }
        }
    }
}

/** L'écran de [tool] : sans branche `else`, un outil du catalogue sans écran ne compile pas. */
@Composable
private fun ToolScreen(tool: ToolCatalog, onBack: () -> Unit) = when (tool) {
    ToolCatalog.Rotate -> RotateScreen(onBack)
}
