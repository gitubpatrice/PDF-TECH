package com.pdftech.pdf_tech.ui.common

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.work.WorkLease
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.newRecents
import com.pdftech.pdf_tech.testing.recentsShown
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File

/** L'écran commun des outils, contre un moteur qui n'échoue que quand le test le dit. */
class ToolScaffoldTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val engine = StallingEngine()
    private val abandoned = mutableListOf<Uri>()
    private val store = TestStore(context)
    private val recents = newRecents(context, store).also { it.documents.launchIn(store.scope) }
    private val stayed = File(context.filesDir, "Resté ${System.nanoTime()}.pdf")
    private val input = DocumentRef.Provider("content://essai/document/entree.pdf")
    private val tool = DocumentTool(
        scope = CoroutineScope(Dispatchers.Main.immediate),
        saved = SavedStateHandle(),
        documents = Documents(context, Dispatchers.IO),
        recents = recents,
        run = ToolRun(
            scope = CoroutineScope(Dispatchers.Main.immediate),
            engine = engine,
            lease = { WorkLease(WorkspaceRef("essai")) {} },
            publish = { _, _, _ -> error("rien à publier") },
        ),
        abandon = { abandoned += it },
    )

    @After
    fun clean() {
        store.close()
        stayed.delete()
    }

    /** Le travail fini pendant qu'elle était posée, la question n'a plus d'objet : le travail suivant ne la ramène pas. */
    @Test
    fun theQuestionBeforeLeavingDoesNotComeBackWithTheNextWork() {
        showTool()
        start()
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        text(R.string.leave_title).assertIsDisplayed()

        compose.runOnIdle { engine.fail() }
        text(R.string.leave_title).assertDoesNotExist()

        start()
        text(R.string.action_cancel).assertIsDisplayed()
        text(R.string.leave_title).assertDoesNotExist()
    }

    /** L'appli morte pendant le sélecteur, la sortie n'existe plus quand il répond. */
    @Test
    fun aDocumentThatArrivesWithNoOutputIsAbandoned() {
        val document = Uri.parse("content://essai/document/vide.pdf")

        compose.runOnUiThread { tool.saveInto(document) }

        assertThat(abandoned).containsExactly(document)
    }

    /** Un fournisseur en ligne peut tarder : ce n'est pas un document sans nom. */
    @Test
    fun aDocumentIsUnnamedOnlyOnceItsProviderAnswered() {
        var document by mutableStateOf(ChosenDocument(input, info = null))
        compose.setContent { DocumentCard(document, onChange = {}) }
        text(R.string.document_loading).assertIsDisplayed()

        document = ChosenDocument(input, DocumentInfo(name = null, size = null))

        text(R.string.document_unnamed).assertIsDisplayed()
    }

    /** Le document qu'on vient de quitter se propose ; celui qui ne se rouvrira pas, non. Un appui le choisit. */
    @Test
    fun theLastDocumentsAreOfferedUntilOneIsChosen() {
        val gone = File(context.filesDir, "Parti ${System.nanoTime()}.pdf")
        listOf(stayed, gone).forEach { it.writeText("%PDF-1.4") }
        listOf(stayed, gone).forEach { recentsShown(recents, DocumentRef.Local(it.path)) }
        gone.delete()
        showTool()

        compose.waitUntil(LISTED_MILLIS) { compose.onAllNodesWithText(stayed.name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(gone.name).assertDoesNotExist()
        compose.onNodeWithText(stayed.name).performClick()

        text(R.string.document_change).assertIsDisplayed()
        assertThat(tool.document.value?.ref).isEqualTo(DocumentRef.Local(stayed.path))
    }

    /** Choisi dans un outil, un document se retrouve à l'accueil comme s'il s'y était ouvert. */
    @Test
    fun aDocumentChosenInAToolIsNoted() {
        stayed.writeText("%PDF-1.4")

        compose.runOnIdle { tool.choose(DocumentRef.Local(stayed.path)) }

        compose.waitUntil(LISTED_MILLIS) { recents.documents.value.orEmpty().any { it.ref == DocumentRef.Local(stayed.path) } }
    }

    private fun showTool() = compose.setContent {
        ToolScaffold(ToolCatalog.Rotate, tool, onStart = {}, ToolNavigation(onBack = { error("quitté") }, onOpen = {})) {}
    }

    private fun text(@StringRes id: Int) = compose.onNodeWithText(context.getString(id))

    private fun start() = compose.runOnIdle {
        tool.choose(input)
        tool.start(" – pivoté") { input, workspace, passwords -> RotatePages(input, workspace, Rotation.QUARTER, passwords) }
    }

    /** Vérifie sans fin, jusqu'à ce que le test fasse échouer la vérification. */
    private class StallingEngine : Engine {
        private var checking = CompletableDeferred<Outcome<Nothing>>()

        fun fail() {
            val failed = checking
            checking = CompletableDeferred()
            failed.complete(Outcome.Failed(Failure.EngineStopped))
        }

        override suspend fun <V : ToolValue> check(request: ToolRequest<V>, inputs: InputOpener): Outcome<Plan<V>> =
            checking.await()

        override fun <V : ToolValue> run(plan: AcceptedPlan<V>, inputs: InputOpener): Flow<JobEvent<V>> = error("jamais accepté")

        override suspend fun openSession(
            input: InputRef,
            password: Password?,
            workspace: WorkspaceRef,
            analysis: Boolean,
            inputs: InputOpener,
        ): Outcome<Session> = error("aucun outil n'ouvre de session ici")
    }

    private companion object {
        const val LISTED_MILLIS = 10_000L
    }
}
