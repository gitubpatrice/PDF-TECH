package com.pdftech.pdf_tech.ui.document

import android.content.Context
import android.provider.DocumentsContract
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newRecents
import com.pdftech.pdf_tech.testing.recentsShown
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Ce que montre l'écran d'un document, que son fournisseur réponde, tarde, ou n'en sache plus rien (D-066, F1). */
class DocumentViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val recents = newRecents(context, store)
    private val documents = FickleDocuments(context.contentResolver)
    private val known = DocumentInfo("Contrat.pdf", size = 7)
    private lateinit var ref: DocumentRef

    @Before
    fun prepare() {
        documents.clear()
        ref = DocumentRef.Provider(documents.document("Contrat.pdf", "contenu".toByteArray()))
    }

    @After
    fun clean() {
        store.close()
        documents.clear()
        giveBackAllAccess(context)
    }

    /** Reçu, et jamais noté dans nos listes. */
    @Test
    fun aDocumentIsShownAsItsProviderDescribesIt() {
        assertThat(detailsOnce { it.info != null }).isEqualTo(DocumentDetails(known))
    }

    /** En ligne, il peut se taire longtemps : ce que nos listes en savent se montre déjà. */
    @Test
    fun aSilentProviderLeavesWhatOurListsKnow() {
        recentsShown(recents, ref)
        documents.mood(Mood.NeverDescribes)

        assertThat(detailsOnce { it.info != null }).isEqualTo(DocumentDetails(known))
    }

    /** Supprimé, il garde le nom sous lequel l'utilisateur le connaît, et l'écran le dit parti. */
    @Test
    fun aDocumentThatIsGoneKeepsItsName() {
        recentsShown(recents, ref)
        documents.clear()

        val details = detailsOnce { it.problem != null && it.info == known }

        assertThat(details).isEqualTo(DocumentDetails(known, problem = InputProblem.NOT_FOUND))
    }

    /** Un fournisseur qui n'en dit rien ne dit pas qu'il est parti : seule une ouverture le prouve (D-070, 2). */
    @Test
    fun whatIsNotDescribedIsNotGone_andWhatIsClosedSaysSo() {
        documents.mood(Mood.SaysNothing)
        assertThat(detailsOnce { it.info != null }).isEqualTo(DocumentDetails(NOTHING_SAID))

        ref = DocumentRef.Provider(DocumentsContract.buildDocumentUri(documents.authority, "jamais-donné.pdf"))
        assertThat(detailsOnce { it.info != null }).isEqualTo(DocumentDetails(NOTHING_SAID, problem = InputProblem.ACCESS_LOST))
    }

    private fun detailsOnce(isReady: (DocumentDetails) -> Boolean): DocumentDetails {
        lateinit var model: DocumentViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val saved = SavedStateHandle(mapOf(DOCUMENT_ARGUMENT to ref))
            model = DocumentViewModel(saved, Documents(context, Dispatchers.IO), recents)
        }
        return runBlocking { withTimeout(READY_MILLIS) { model.details.first(isReady) } }
    }

    private companion object {
        val NOTHING_SAID = DocumentInfo(name = null, size = null)
        const val READY_MILLIS = 10_000L
    }
}
