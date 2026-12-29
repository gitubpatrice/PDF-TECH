package com.pdftech.pdf_tech.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable

/**
 * Les déplacements qu'un écran peut demander, obéis seulement tant qu'il est celui du dessus. Repris d'Agenda Tech
 * (ed9b50a, `ui/navigation/ScreenNavigation.kt`).
 *
 * Un écran qui part se dessine encore, et prend encore les appuis, le temps de la transition : un second appui sur
 * « Retour » y retirait aussi l'écran du dessous, et laissait une fenêtre blanche ; un double appui ouvrait deux fois le
 * même écran.
 */
@Stable
class ScreenNavigation(private val controller: NavHostController, private val entry: NavBackStackEntry) {
    fun open(route: String) {
        if (isOnTop()) controller.navigate(route)
    }

    fun back() {
        if (isOnTop()) controller.popBackStack()
    }

    private fun isOnTop(): Boolean = controller.currentBackStackEntry?.id == entry.id
}

/** Une destination dont l'écran se déplace par sa propre [ScreenNavigation], jamais par [controller] lui-même. */
fun NavGraphBuilder.screen(
    controller: NavHostController,
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable ScreenNavigation.() -> Unit,
) {
    composable(route, arguments) { entry ->
        remember(controller, entry) { ScreenNavigation(controller, entry) }.content()
    }
}
