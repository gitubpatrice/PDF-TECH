package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

/** Les entrées (D-063, C1 et C2) : ce qu'un fournisseur en dit, ce qui s'ouvre, et ce qui ne s'ouvre jamais. */
class DocumentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fickle = FickleDocuments(context.contentResolver)
    private val documents = Documents(context, Dispatchers.IO)
    private val local = File(context.filesDir, "Relevé.pdf")

    @Before
    @After
    fun clean() {
        fickle.clear()
        local.delete()
    }

    @Test
    fun aDocumentIsDescribedAndOpened() {
        val uri = fickle.document("Contrat.pdf", "contenu".toByteArray())

        assertThat(describe(DocumentRef.Provider(uri))).isEqualTo(DocumentInfo("Contrat.pdf", size = 7))
        assertThat(contentOf(open(uri))).isEqualTo("contenu")
    }

    @Test
    fun aDocumentThatIsGoneSaysSo() {
        val uri = fickle.document("Contrat.pdf")
        fickle.clear()

        assertThat(open(uri)).isEqualTo(InputOpening.Unavailable(InputProblem.NOT_FOUND))
        assertThat(describe(DocumentRef.Provider(uri))).isEqualTo(DocumentInfo(name = null, size = null))
    }

    /** Un document de la 1.x n'a pas de fournisseur : l'appli l'ouvre par son chemin (D-066, A1). */
    @Test
    fun aFileOfOurListsIsDescribedAndOpenedByItsPath() {
        val ref = DocumentRef.Local(local.apply { writeText("contenu") }.path)

        assertThat(describe(ref)).isEqualTo(DocumentInfo("Relevé.pdf", size = 7))
        assertThat(contentOf(open(ref))).isEqualTo("contenu")
    }

    /** L'accès complet éteint n'est pas un document perdu : l'écran ne le dit pas introuvable. */
    @Test
    fun aFileThatIsGoneIsNotAFileThatIsClosed() {
        val ref = DocumentRef.Local(local.path)
        assertThat(open(ref)).isEqualTo(InputOpening.Unavailable(InputProblem.NOT_FOUND))
        assertThat(describe(ref)).isEqualTo(DocumentInfo(name = null, size = null))

        local.writeText("contenu")
        check(local.setReadable(false))

        assertThat(open(ref)).isEqualTo(InputOpening.Unavailable(InputProblem.ACCESS_LOST))
    }

    /** Un fournisseur en ligne qui attend le réseau : l'annulation va jusqu'à lui, et l'ouverture cesse. */
    @Test(timeout = STOPPED_MILLIS)
    fun anOpeningThatWaitsStopsWhenCancelled() {
        val uri = fickle.document("Contrat.pdf")
        fickle.mood(Mood.NeverAnswers)
        val signal = CancellationSignal()
        thread {
            Thread.sleep(OPENING_MILLIS)
            signal.cancel()
        }

        assertThrows(OperationCanceledException::class.java) { open(uri, signal) }
    }

    /** Sans la permission que donne le sélecteur, rien ne s'ouvre. */
    @Test
    fun aDocumentWhosePermissionIsGoneSaysSo() {
        val authority = fickle.tree.authority

        assertThat(open(Uri.parse("content://$authority/document/jamais-prete.pdf")))
            .isEqualTo(InputOpening.Unavailable(InputProblem.ACCESS_LOST))
    }

    /** Une autre appli ne nous fait pas lire nos fichiers privés, ni par leur chemin, ni par notre propre fournisseur. */
    @Test
    fun ourOwnFilesAreNeverOpenedForSomeoneElse() {
        val secret = File(context.filesDir, "secret").apply { writeText("privé") }
        val provider = "${context.packageName}.fileprovider"

        val hostile = listOf(
            Uri.fromFile(secret),
            Uri.parse("file://hote${secret.path}"),
            Uri.parse("content://$provider/outputs/Contrat.pdf"),
            Uri.parse("content://0@$provider/outputs/Contrat.pdf"),
            Uri.parse("content:///sans-autorite"),
        )

        for (uri in hostile) {
            assertThat(open(uri)).isEqualTo(InputOpening.Unavailable(InputProblem.OPEN_FAILED))
            assertThat(documents.received(uri)).isNull()
            assertThat(lend(DocumentRef.Provider(uri))).isNull()
        }
        secret.delete()
    }

    /** Prêté : ce qui est à un autre, et nos sorties. Un document de la 1.x encore privé ne sort pas ainsi (D-066, F4). */
    @Test
    fun onlyWhatIsAlreadyOutsideIsLent() {
        val foreign = Uri.parse("content://essai/document/a.pdf")

        @Suppress("DEPRECATION") // Le chemin réel que l'accès complet montre.
        val storage = Environment.getExternalStorageDirectory()
        val shared = File(storage, "Download/a b.pdf")

        assertThat(lend(DocumentRef.Provider(foreign))).isEqualTo(foreign)
        val volume = storage.canonicalPath.removePrefix("/storage/")
        assertThat(lend(DocumentRef.Local(shared.path)))
            .isEqualTo(Uri.parse("content://${context.packageName}.fileprovider/volumes/$volume/Download/a%20b.pdf"))
        assertThat(lend(DocumentRef.Local(local.path))).isNull()
    }

    /** Ni les données d'une autre appli, ni ce qu'un chemin détourné ferait passer pour un fichier rangé (D-069, 7). */
    @Test
    fun whatAndroidReservesIsNeverLent() {
        @Suppress("DEPRECATION") // Le chemin réel que l'accès complet montre.
        val storage = Environment.getExternalStorageDirectory()
        val hidden = listOf(
            "$storage/Android/data/com.example/files/a.pdf",
            "$storage/android/OBB/com.example/a.pdf",
            "$storage/Download/../Android/data/com.example/a.pdf",
            "$storage/../../..${local.path}",
            "/storage/emulated",
            "${storage}bis/a.pdf",
        )

        for (path in hidden) assertThat(lend(DocumentRef.Local(path))).isNull()
    }

    private fun lend(ref: DocumentRef): Uri? = runBlocking { documents.lend(ref) }

    private fun describe(ref: DocumentRef): DocumentInfo = runBlocking { documents.describe(ref) }

    private fun open(uri: Uri, signal: CancellationSignal = CancellationSignal()): InputOpening =
        open(DocumentRef.Provider(uri), signal)

    private fun open(ref: DocumentRef, signal: CancellationSignal = CancellationSignal()): InputOpening {
        val input = InputRef(0)
        return documents.opener(mapOf(input to ref)).open(input, signal)
    }

    private fun contentOf(opening: InputOpening): String {
        val descriptor = (opening as InputOpening.Opened).descriptor
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().decodeToString() }
    }

    private companion object {
        /** Le temps que l'ouverture arrive chez le fournisseur : annulée avant, elle ne partirait même pas. */
        const val OPENING_MILLIS = 500L

        /** Une ouverture que rien n'arrête attendrait sans fin, et le test avec elle. */
        const val STOPPED_MILLIS = 30_000L
    }
}
