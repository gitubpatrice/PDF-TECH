package com.pdftech.pdf_tech.ui.home

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.testing.FickleDocuments
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * L'accueil et l'écran d'un document, comme l'utilisateur les voit (D-066, D et F1) : le vrai graphe, les vrais récents de
 * l'appli, où d'autres documents peuvent déjà être. Seul le sélecteur du système est remplacé : il rend [picked].
 */
class HomeScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val documents = FickleDocuments(instrumentation.targetContext.contentResolver)
    private val name = "Relevé 100 % sûr ${System.nanoTime()}.pdf"
    private lateinit var picked: Uri

    private val picker = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
            if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
                Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(picked))
            } else {
                null
            }
    }

    @Before
    fun prepare() {
        documents.clear()
        picked = documents.document(name)
        instrumentation.addMonitor(picker)
    }

    @After
    fun clean() {
        instrumentation.removeMonitor(picker)
        documents.clear()
    }

    /** Ouvert, il a son écran, passe dans un outil sans se chercher de nouveau, et se retrouve à l'accueil. */
    @Test
    fun anOpenedDocumentGoesIntoATool_andIsFoundAgainAtHome() {
        open()

        button(R.string.tool_rotate_title).performClick()
        waitFor(text(R.string.tool_rotate_action))
        waitFor(name)

        back()
        back()
        // « Reprendre » ne montre que ce qui se rouvre : sa permission tient.
        waitFor(text(R.string.home_resume))
        waitFor(name)
        // Il est aussi dans les récents : une recherche ne garde que les listes.
        search(name.inPlainCapitals())
        waitFor(text(R.string.home_recents))
        waitFor(name)
    }

    /** L'étoile de l'écran d'un document est celle de l'accueil ; retiré de la liste, il n'y est plus, et le fichier reste. */
    @Test
    fun aStarIsTheSameEverywhere_andAForgottenDocumentLeavesTheList() {
        open()
        val star = compose.onNodeWithContentDescription(text(R.string.document_favorite))
        star.assertIsOff().performClick()
        compose.waitUntil(WAIT_MILLIS) { runCatching { star.assertIsOn() }.isSuccess }
        back()
        search(name)
        waitFor(text(R.string.home_favorites))
        // Dans une liste, chaque étoile dit de quel document (D-070, 13).
        compose.onNodeWithContentDescription(text(R.string.document_favorite_named, name)).assertIsOn()

        more().performClick()
        button(R.string.recent_forget).performClick()

        waitFor(text(R.string.recent_forgotten))
        waitFor(text(R.string.search_nothing))
        assertThat(documents.read(name)).isNotNull()
    }

    /** Sans les accents, et sans la casse. */
    @Test
    fun aSearchKeepsWhatItNames() {
        open()
        back()

        search(name.inPlainCapitals())
        waitFor(name)
        compose.onNodeWithContentDescription(text(R.string.search_clear)).performClick()
        search("aucun document ne porte ce nom")

        waitFor(text(R.string.search_nothing))
        assertThat(shown(name)).isEqualTo(0)
    }

    @Test
    fun aToolIsFoundByWhatItDoes() {
        button(R.string.home_tab_tools).performClick()

        button(R.string.search_tools).performTextInput(text(R.string.tool_rotate_summary).take(SOME_LETTERS).uppercase())
        button(R.string.tool_rotate_title).assertIsDisplayed()
        button(R.string.search_tools).performTextInput("rien de tel")

        button(R.string.search_nothing).assertIsDisplayed()
        assertThat(shown(text(R.string.tool_rotate_title))).isEqualTo(0)
    }

    /** Le choix se garde, et l'écran refait le montre. */
    @Test
    fun aChosenThemeStays() {
        try {
            chooseTheme(R.string.theme_dark)
            button(R.string.action_close).performClick()
            compose.activityRule.scenario.recreate()

            openThemes()
            compose.waitUntil(WAIT_MILLIS) { runCatching { button(R.string.theme_dark).assertIsSelected() }.isSuccess }
            button(R.string.action_close).performClick()
        } finally {
            chooseTheme(R.string.theme_system)
        }
    }

    private fun openThemes() {
        compose.onNodeWithContentDescription(text(R.string.home_menu)).performClick()
        button(R.string.theme_title).performClick()
    }

    private fun chooseTheme(@StringRes theme: Int) {
        openThemes()
        button(theme).performClick()
        compose.waitUntil(WAIT_MILLIS) { runCatching { button(theme).assertIsSelected() }.isSuccess }
    }

    private fun open() {
        button(R.string.home_open).performClick()
        waitFor(text(R.string.document_tools))
        waitFor(name)
    }

    /** Le sien : d'autres documents en ont un. */
    private fun more(): SemanticsNodeInteraction = compose.onNodeWithContentDescription(text(R.string.document_more, name))

    private fun search(searched: String) {
        waitFor(text(R.string.search_documents))
        button(R.string.search_documents).performTextInput(searched)
    }

    private fun String.inPlainCapitals(): String = uppercase().replace('É', 'E')

    private fun back() = compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()

    /** Quitte à faire défiler la liste : un petit écran ne montre pas tout l'accueil. */
    private fun waitFor(text: String) {
        compose.waitUntil(WAIT_MILLIS) { shown(text) > 0 || isReachedByScrolling(text) }
        compose.onAllNodesWithText(text).onFirst().assertExists()
    }

    private fun isReachedByScrolling(text: String): Boolean =
        runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text)) }.isSuccess

    private fun shown(text: String): Int = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun button(@StringRes id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))

    /** Dans la langue de l'activité, celle que l'écran montre. */
    private fun text(@StringRes id: Int, vararg values: Any): String = compose.activity.getString(id, *values)

    private companion object {
        const val WAIT_MILLIS = 10_000L
        const val SOME_LETTERS = 12
    }
}
