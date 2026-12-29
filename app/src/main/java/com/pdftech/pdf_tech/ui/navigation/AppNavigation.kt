package com.pdftech.pdf_tech.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.pdftech.pdf_tech.ui.browse.BrowseScreen
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.common.ToolNavigation
import com.pdftech.pdf_tech.ui.document.DocumentScreen
import com.pdftech.pdf_tech.ui.home.HomeScreen
import com.pdftech.pdf_tech.ui.legacy.LegacyScreen
import com.pdftech.pdf_tech.ui.tools.rotate.RotateScreen

private const val HOME = "home"
private const val LEGACY = "legacy"
private const val DOCUMENT = "document"
private const val BROWSE = "browse"

/** La route d'un outil, tirée du catalogue : aucune n'est écrite à la main. */
private val ToolCatalog.route: String get() = "tool/$name"

/** Tous les écrans de l'appli. [received] vient d'une autre appli, et s'ouvre dès qu'il arrive. */
@Composable
fun AppNavigation(received: ReceivedDocument?, onReceivedOpened: () -> Unit) {
    val controller = rememberNavController()
    NavHost(controller, startDestination = HOME) {
        screen(controller, HOME) {
            HomeScreen(
                onOpenTool = { open(it.route) },
                onOpenDocument = { open(documentArgument.routeTo(DOCUMENT, it)) },
                onOpenPlace = { open(placeArgument.routeTo(BROWSE, it)) },
                onOpenLegacy = { open(LEGACY) },
            )
        }
        screen(controller, LEGACY) { LegacyScreen(onBack = ::back) }
        screen(controller, BROWSE, placeArgument) {
            BrowseScreen(
                onOpenDocument = { open(documentArgument.routeTo(DOCUMENT, it)) },
                onOpenPlace = { open(placeArgument.routeTo(BROWSE, it)) },
                onBack = ::back,
            )
        }
        screen(controller, DOCUMENT, documentArgument) {
            DocumentScreen(onOpenTool = { tool, document -> open(documentArgument.routeTo(tool.route, document)) }, onBack = ::back)
        }
        ToolCatalog.entries.forEach { tool ->
            screen(controller, tool.route, documentArgument) {
                ToolScreen(tool, ToolNavigation(onBack = ::back, onOpen = { open(documentArgument.routeTo(DOCUMENT, it)) }))
            }
        }
    }
    LaunchedEffect(received) {
        if (received != null) {
            controller.navigate(documentArgument.routeTo(DOCUMENT, received.ref)) {
                // Le retour ramène chez l'expéditeur, pas à un accueil que personne n'a demandé (D-068, 4).
                if (received.isAtLaunch) popUpTo(HOME) { inclusive = true }
            }
            onReceivedOpened()
        }
    }
}

/** L'écran de [tool] : sans branche `else`, un outil du catalogue sans écran ne compile pas. */
@Composable
private fun ToolScreen(tool: ToolCatalog, navigation: ToolNavigation) = when (tool) {
    ToolCatalog.Rotate -> RotateScreen(navigation)
}
