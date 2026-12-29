package com.pdftech.pdf_tech.ui.navigation

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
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
class ScreenNavigation(
    private val controller: NavHostController,
    private val entry: NavBackStackEntry,
    private val activity: Activity?,
) {
    fun open(route: String) {
        if (isOnTop()) controller.navigate(route)
    }

    /** Sans écran dessous, comme un document reçu au lancement, l'activité se ferme : le dernier retiré, elle serait blanche. */
    fun back() {
        if (!isOnTop()) return
        if (controller.previousBackStackEntry == null) activity?.finish() else controller.popBackStack()
    }

    private fun isOnTop(): Boolean = controller.currentBackStackEntry?.id == entry.id
}

/**
 * Une destination dont l'écran se déplace par sa propre [ScreenNavigation], jamais par [controller] lui-même. Il reçoit [argument],
 * si sa route le porte.
 */
internal fun NavGraphBuilder.screen(
    controller: NavHostController,
    route: String,
    argument: TextArgument<*>? = null,
    content: @Composable ScreenNavigation.() -> Unit,
) {
    composable(argument?.patternOf(route) ?: route, listOfNotNull(argument?.declared)) { entry ->
        val activity = LocalActivity.current
        remember(controller, entry, activity) { ScreenNavigation(controller, entry, activity) }.content()
    }
}
