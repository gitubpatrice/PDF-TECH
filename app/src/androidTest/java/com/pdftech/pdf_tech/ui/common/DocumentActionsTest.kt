package com.pdftech.pdf_tech.ui.common

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentStates
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.recents.MAX_FAVORITES
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newRecents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStoreException
import java.time.Instant

/** Ce que répondent les gestes d'un document, dans une liste comme sur son écran (D-066, D3). */
class DocumentActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val access = DocumentAccess(context)
    private val documents = Documents(context, Dispatchers.IO)
    private val fickle = FickleDocuments(context.contentResolver)
    private val local = File(context.filesDir, "geste.pdf")
    private val ref = DocumentRef.Local(local.path)
    private val passing = DocumentRef.Provider(DocumentsContract.buildDocumentUri(fickle.authority, "jamais-donné.pdf"))
    private val recents = newRecents(context, store, access = access)
    private val states = DocumentStates(context, access, documents, Dispatchers.IO)
    private val actions = DocumentActions(recents, states, documents)

    /** Ce qui a été prêté. */
    private val given = mutableListOf<Uri>()

    @Before
    fun prepare() = local.writeText("%PDF-1.4")

    @After
    fun clean() {
        store.close()
        giveBackAllAccess(context)
        local.delete()
    }

    /** Reçu pour cette fois seulement, il se prête encore maintenant. */
    @Test
    fun aDocumentIsLentWhileItIsThere() {
        val refusal = answerTo {
            handOver(passing) {
                given += it
                false
            }
        }

        assertThat(given).containsExactly(passing.address)
        assertThat(refusal).isEqualTo(uiText(R.string.input_access_lost))
    }

    /** Un document reçu n'entre dans les récents que par un geste de l'utilisateur (D-066, B6) ; refusé, ce n'en est pas un. */
    @Test
    fun aDocumentIsNotedOnceItIsLent() {
        val (refused, lent) = List(2) { DocumentRef.Provider(fickle.document("prêté-$it.pdf")) }

        answerTo { handOver(refused) { false } }
        // Noter prend la permission aussitôt ; la liste, elle, s'écrit plus tard, et ne prouverait rien.
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).doesNotContain(refused.address)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { actions.handOver(lent) { true } }

        val noted = runBlocking { withTimeout(ANSWER_MILLIS) { recents.documents.filterNotNull().first { it.isNotEmpty() } } }
        assertThat(noted.map { it.ref }).containsExactly(lent)
    }

    /** Un fichier que nous ne lisons plus : son destinataire n'en lirait rien, sans que rien le dise (D-070, 8). */
    @Test
    fun whatIsPrivateClosedOrGoneIsNotLent_andWhyIsSaid() {
        assertThat(lend(ref)).isEqualTo(uiText(R.string.document_still_private))
        check(local.setReadable(false))
        assertThat(lend(ref)).isEqualTo(uiText(R.string.input_access_lost))
        local.delete()
        assertThat(lend(ref)).isEqualTo(uiText(R.string.open_file_gone))

        assertThat(given).isEmpty()
    }

    @Test
    fun aFavoriteThatIsNotTakenSaysWhy() {
        assertThat(answerTo { favor(passing, true) }).isEqualTo(uiText(R.string.favorite_not_kept))

        val full = List(MAX_FAVORITES) {
            RecentDocument(DocumentRef.Local("/documents/$it.pdf"), DocumentInfo("$it.pdf", 1), Instant.EPOCH, isFavorite = true)
        }
        runBlocking { store.data.edit { RecentsEntry().put(it, full) } }
        assertThat(answerTo { favor(ref, true) }).isEqualTo(uiText(R.string.favorites_full, MAX_FAVORITES))
    }

    /** Le document se rouvrirait : c'est l'étoile qui n'a pas pu s'écrire (D-070, 12). */
    @Test
    fun aFavoriteThatCouldNotBeWrittenIsNotADocumentThatWouldNotReopen() {
        val mute = newRecents(context, store, RecentsCipher { throw KeyStoreException("le Keystore ne répond pas") }, access)

        val answer = answerTo(DocumentActions(mute, states, documents)) { favor(ref, true) }

        assertThat(answer).isEqualTo(uiText(R.string.recents_not_written))
    }

    private fun lend(ref: DocumentRef): UiText = answerTo {
        handOver(ref) {
            given += it
            true
        }
    }

    /** Appuie comme l'écran, sur le fil principal, puis attend ce qui s'en dit. */
    private fun answerTo(actions: DocumentActions = this.actions, press: DocumentActions.() -> Unit): UiText {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            actions.messageRead()
            actions.press()
        }
        return runBlocking { withTimeout(ANSWER_MILLIS) { actions.message.filterNotNull().first() } }
    }

    private companion object {
        const val ANSWER_MILLIS = 10_000L
    }
}
