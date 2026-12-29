package com.pdftech.pdf_tech.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Un second appui sur un écran qui part ne fait rien ([ScreenNavigation]). Repris d'Agenda Tech (ed9b50a).
 *
 * Un vrai `NavHost`, et la fonction [screen] de l'appli. L'horloge s'arrête entre les deux appuis : le premier a changé
 * d'écran, et rien n'est encore dessiné ; le second tombe sur l'écran quitté, comme celui d'un doigt rapide.
 */
class ScreenNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var controller: NavHostController

    @Before
    fun setUp() {
        compose.setContent {
            controller = rememberNavController()
            NavHost(controller, startDestination = HOME) {
                screen(controller, HOME) {
                    Button(onClick = { open(DETAIL) }, Modifier.testTag(HOME)) { Text("open") }
                }
                screen(controller, DETAIL) {
                    Button(onClick = ::back, Modifier.testTag(DETAIL)) { Text("back") }
                }
                screen(controller, CLOSES_ITSELF) {
                    LaunchedEffect(Unit) { back() }
                }
            }
        }
    }

    @Test
    fun twoQuickTapsOnBackStopAtTheScreenUnderneath() {
        compose.onNodeWithTag(HOME).performClick()

        tapTwice(DETAIL)

        compose.onNodeWithTag(HOME).assertIsDisplayed()
    }

    @Test
    fun twoQuickTapsOpenAScreenOnce() {
        tapTwice(HOME)

        compose.onNodeWithTag(DETAIL).performClick()

        compose.onNodeWithTag(HOME).assertIsDisplayed()
    }

    @Test
    fun aScreenOnTopMayLeaveByItselfAtAnyTime() {
        compose.runOnIdle { controller.navigate(CLOSES_ITSELF) }

        compose.onNodeWithTag(HOME).assertIsDisplayed()
    }

    /** Un document reçu au lancement n'a rien dessous : retiré, il laisserait une fenêtre blanche (D-068, 4). */
    @Test
    fun theLastScreenClosesTheActivity() {
        compose.runOnIdle { controller.navigate(DETAIL) { popUpTo(HOME) { inclusive = true } } }

        compose.onNodeWithTag(DETAIL).performClick()

        assertThat(compose.activity.isFinishing).isTrue()
    }

    private fun tapTwice(tag: String) {
        compose.onNodeWithTag(tag).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag(tag).performClick()
        compose.onNodeWithTag(tag).performClick()
        compose.mainClock.autoAdvance = true
    }

    private companion object {
        const val HOME = "home"
        const val DETAIL = "detail"
        const val CLOSES_ITSELF = "closes_itself"
    }
}
