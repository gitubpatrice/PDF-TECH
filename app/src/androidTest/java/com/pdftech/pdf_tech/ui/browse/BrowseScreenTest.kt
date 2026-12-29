package com.pdftech.pdf_tech.ui.browse

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.storage.StorageManager
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.TruthJUnit.assume
import com.pdftech.pdf_tech.MainActivity
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.NeedsAllFiles
import com.pdftech.pdf_tech.testing.StrangerFile
import com.pdftech.pdf_tech.testing.allowAllFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Les fichiers du téléphone, comme l'utilisateur les parcourt (D-066, E ; D-069) : le vrai graphe et les vrais réglages de l'appli.
 * Seuls le sélecteur de dossiers et la page de réglages d'Android sont remplacés : l'un rend le dossier d'essai, l'autre se ferme.
 */
class BrowseScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val documents = FickleDocuments(instrumentation.targetContext.contentResolver)
    private val stranger = StrangerFile(instrumentation.targetContext, documents)

    /** Un nom par lancement : les vrais récents de l'appli gardent ceux d'avant, qui passeraient pour celui-ci. */
    private val invoice = "Facture ${System.nanoTime()}.pdf"

    private val android = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? = when (intent.action) {
            Intent.ACTION_OPEN_DOCUMENT_TREE -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(documents.grantTree()))
            MANAGE_ALL_FILES -> Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            else -> null
        }
    }

    @Before
    fun prepare() {
        documents.clear()
        allowSharedStorage()
        forgetFullAccess()
        instrumentation.addMonitor(android)
    }

    @After
    fun clean() {
        instrumentation.removeMonitor(android)
        forgetFullAccess()
        stranger.clear()
        documents.clear()
    }

    /** Un dossier confié s'ouvre aussitôt, se parcourt, et se retrouve à l'accueil ; son document va dans un outil. */
    @Test
    fun aChosenFolderIsWalkedThrough_andFoundAgainAtHome() {
        documents.document("Reçus/$invoice")
        documents.document("Contrat.pdf")
        home(text(R.string.files_folder)).performClick()
        waitFor("Contrat.pdf")

        compose.onNodeWithText("Reçus").performClick()
        waitFor(invoice)
        assertThat(shown("Contrat.pdf")).isEqualTo(0)
        compose.onNodeWithText(invoice).performClick()
        waitFor(text(R.string.document_tools))

        back()
        waitFor(invoice)
        back()
        waitFor("Contrat.pdf")
        back()
        // Ouvert, le document est dans les récents ; le dossier aussi se retrouve.
        waitForHome(invoice)
        waitForHome("racine")
        compose.onNodeWithContentDescription(text(R.string.files_folder_last)).assertExists()
        home("racine").performClick()
        waitFor("Contrat.pdf")
    }

    /** Son fournisseur n'en dit pas le nom : TalkBack annoncerait un écran sans titre (D-070, 13). */
    @Test
    fun aFolderWithoutANameStillHasATitle() {
        documents.document("Contrat.pdf")
        documents.mood(Mood.SaysNothing)
        home(text(R.string.files_folder)).performClick()

        waitFor("Contrat.pdf")
        button(R.string.folder_unnamed).assertIsDisplayed()
    }

    /** Écrite comme une note, une panne ressemblerait à un dossier vide, et TalkBack n'en dirait rien (D-071, 3). */
    @Test
    fun aFolderThatCannotBeReadIsAnnouncedAsAProblem() {
        documents.mood(Mood.BreaksWhileListing)
        home(text(R.string.files_folder)).performClick()

        waitFor(text(R.string.browse_failed))
        compose.onNode(hasText(text(R.string.browse_failed)) and hasAnyAncestor(keyIsDefined(SemanticsProperties.LiveRegion)))
            .assertIsDisplayed()
    }

    /** Allumé dans le menu, l'accès montre les PDF des autres applis et ouvre l'explorateur ; éteint, tout redevient comme avant. */
    @Test
    @NeedsAllFiles
    fun fullAccessShowsEveryPdf_andOpensTheExplorer() {
        assume().that(Build.VERSION.SDK_INT).isNotEqualTo(Build.VERSION_CODES.Q)
        allowAllFiles()
        val file = stranger.put("%PDF-1.4".toByteArray())
        // L'accueil relit l'accès à chaque retour à l'écran.
        compose.activityRule.scenario.recreate()
        fullAccess(R.string.action_allow)
        waitForHome(text(R.string.files_browse))

        home(text(R.string.files_phone)).performClick()
        find(file.name)
        back()

        home(text(R.string.files_browse)).performClick()
        waitFor(volume())
        compose.onNodeWithText(volume()).performClick()
        find("Download").performClick()
        find(file.name).performClick()
        waitFor(text(R.string.document_tools))
        repeat(BACK_FROM_THE_EXPLORER) { back() }

        fullAccess(R.string.full_off)
        compose.waitUntil(WAIT_MILLIS) { shown(text(R.string.files_browse)) == 0 }
    }

    @Test
    fun androidTenHasNoFullAccess_andSaysWhatItHides() {
        assume().that(Build.VERSION.SDK_INT).isEqualTo(Build.VERSION_CODES.Q)
        compose.onNodeWithContentDescription(text(R.string.home_menu)).performClick()
        button(R.string.theme_title).assertIsDisplayed()
        assertThat(shown(text(R.string.full_title))).isEqualTo(0)
        button(R.string.theme_title).performClick()
        button(R.string.action_close).performClick()

        home(text(R.string.files_phone)).performClick()

        waitFor(text(R.string.browse_only_ours))
    }

    /** Les réglages sont ceux de l'appli : un essai interrompu y laisserait l'accès allumé pour le suivant. */
    private fun forgetFullAccess() = compose.activityRule.scenario.onActivity { activity ->
        runBlocking { activity.settings.chooseFullStorage(isOn = false) }
    }

    private fun fullAccess(@StringRes answer: Int) {
        compose.onNodeWithContentDescription(text(R.string.home_menu)).performClick()
        button(R.string.full_title).performClick()
        button(answer).performClick()
    }

    /** Sous le nom que lui donne Android, dans la langue de l'activité. */
    private fun volume(): String =
        compose.activity.getSystemService(StorageManager::class.java).primaryStorageVolume.getDescription(compose.activity)

    /** Cherche [name], et rend sa carte ; le champ de recherche porte le même texte. */
    private fun find(name: String): SemanticsNodeInteraction {
        waitFor(text(R.string.search_documents))
        button(R.string.search_documents).performTextInput(name)
        compose.waitUntil(WAIT_MILLIS) { shown(name) == 2 }
        return compose.onAllNodesWithText(name).onLast()
    }

    private fun back() {
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.waitForIdle()
    }

    /** Une carte de l'accueil, peut-être sous le pli. */
    private fun home(text: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        return compose.onAllNodesWithText(text).onFirst()
    }

    private fun waitForHome(text: String) = compose.waitUntil(WAIT_MILLIS) {
        runCatching { home(text).assertExists() }.isSuccess
    }

    private fun waitFor(text: String) = compose.waitUntil(WAIT_MILLIS) { shown(text) > 0 }

    private fun shown(text: String): Int = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun button(@StringRes id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))

    private fun text(@StringRes id: Int): String = compose.activity.getString(id)

    private companion object {
        const val WAIT_MILLIS = 15_000L

        /** Le document, Download, le volume, les volumes. */
        const val BACK_FROM_THE_EXPLORER = 4
        const val MANAGE_ALL_FILES = "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"
    }
}
