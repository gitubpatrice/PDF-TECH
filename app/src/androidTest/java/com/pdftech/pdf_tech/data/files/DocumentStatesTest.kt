package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.database.MatrixCursor
import android.os.Build
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.MediaStore.MediaColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.StrangerFile
import com.pdftech.pdf_tech.testing.allowSharedStorage
import com.pdftech.pdf_tech.testing.facingMediaStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newClaims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/** Ce que sont devenus les documents de nos listes, et ce qui se rouvrira un autre jour (D-067, 3). */
class DocumentStatesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fickle = FickleDocuments(context.contentResolver)
    private val stranger = StrangerFile(context, fickle)
    private val access = DocumentAccess(context)
    private val local = File(context.filesDir, "état.pdf")
    private val name = "état-${System.nanoTime()}"

    @Before
    fun prepare() {
        allowSharedStorage()
        fickle.clear()
        local.writeText("%PDF-1.4")
    }

    @After
    fun clean() {
        stranger.clear()
        fickle.clear()
        giveBackAllAccess(context)
        PublicFiles("PDF Tech").clear(startingWith = name)
        local.delete()
    }

    /** L'accès complet éteint n'est pas un document perdu. */
    @Test
    fun aFileIsThere_orClosed_orGone() {
        val ref = DocumentRef.Local(local.path)
        assertThat(stateOf(ref)).isEqualTo(DocumentState.Available)

        check(local.setReadable(false))
        assertThat(stateOf(ref)).isEqualTo(DocumentState.AccessLost)

        local.delete()
        assertThat(stateOf(ref)).isEqualTo(DocumentState.Missing)
    }

    /**
     * Entré dans les récents par l'accès complet, retiré depuis : le PDF d'une autre appli est toujours là, et Android laisse
     * voir qu'il existe. Avant Android 11, cet accès n'existe pas.
     */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    fun aFileOfSomeoneElseIsClosedOnceFullAccessIsGone() {
        val ref = DocumentRef.Local(stranger.put("%PDF-1.4".encodeToByteArray()).path)

        assertThat(stateOf(ref)).isEqualTo(DocumentState.AccessLost)
        assertThat(runBlocking { Documents(context, Dispatchers.IO).problemOf(ref) }).isEqualTo(InputProblem.ACCESS_LOST)
    }

    /** Seule la permission durable compte ; et le fournisseur, peut-être en ligne, ne se dérange pas. */
    @Test(timeout = STUCK_MILLIS)
    fun aDocumentOfSomeoneElseIsWorthItsPermission_andItsProviderIsNotAsked() {
        val held = fickle.document("a.pdf").also(access::hold)
        val passing = DocumentsContract.buildDocumentUri(fickle.authority, "jamais-donné.pdf")
        fickle.mood(Mood.NeverDescribes)

        val states = statesOf(DocumentRef.Provider(held), DocumentRef.Provider(passing))

        assertThat(states).containsExactly(
            DocumentRef.Provider(held),
            DocumentState.Available,
            DocumentRef.Provider(passing),
            DocumentState.AccessLost,
        )
    }

    /** Nos sorties n'ont pas de permission durable : depuis Android 10, c'est leur ligne dans MediaStore qui les dit là. */
    @Test
    fun anOutputIsThereUntilItIsDeleted() {
        val (kept, deleted) = List(2) { publish("$name-$it.pdf") }

        assertThat(statesOf(kept.second, deleted.second).values).containsExactly(DocumentState.Available, DocumentState.Available)
        assertThat(deleted.first()).isTrue()

        assertThat(stateOf(kept.second)).isEqualTo(DocumentState.Available)
        assertThat(stateOf(deleted.second)).isEqualTo(DocumentState.Missing)
    }

    /** Sa ligne reste dans MediaStore, toujours jusqu'à Android 10 : la croire ferait partager un fichier disparu (D-072). */
    @Test
    fun anOutputErasedBehindMediaStoreIsGone() {
        val (kept, erased) = List(2) { publish("$name-$it.pdf").second }
        PublicFiles("PDF Tech").eraseBehindMediaStore(startingWith = "$name-1")

        runBlocking {
            assertThat(states(context).of(kept)).isEqualTo(DocumentState.Available)
            assertThat(states(context).of(erased)).isEqualTo(DocumentState.Missing)
        }
    }

    /** Sous Android 8 et 9 sans la permission de stockage ; et sur une carte retirée, dont le volume n'est plus connu. */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aMediaStoreThatRefusesIsNotADeletedDocument() {
        val ref = DocumentRef.Provider("content://media/external/file/1")

        val closed = context.facingMediaStore { throw SecurityException("sans permission") }
        val removed = context.facingMediaStore { throw IllegalArgumentException("volume inconnu") }

        assertThat(stateOf(ref, closed)).isEqualTo(DocumentState.AccessLost)
        assertThat(stateOf(ref, removed)).isEqualTo(DocumentState.Missing)
    }

    /** Vue par l'accès complet, une ligne qui n'est pas à nous disparaîtrait avec lui (D-070, 3). */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun onlyOurOwnRowsWillReopen() {
        val (ours, other, twisted) = listOf("1", "2", "tordue")
            .map { DocumentRef.Provider("content://media/external/file/$it") }
        val full = context.facingMediaStore {
            MatrixCursor(arrayOf(MediaColumns._ID, MediaColumns.OWNER_PACKAGE_NAME)).apply {
                addRow(arrayOf<Any>(1L, context.packageName))
                addRow(arrayOf<Any>(2L, "com.example"))
            }
        }

        val states = runBlocking { states(full).of(listOf(ours, other, twisted)) }

        assertThat(states).containsExactly(
            ours,
            DocumentState.Available,
            other,
            DocumentState.AccessLost,
            twisted,
            DocumentState.Missing,
        )
    }

    /** Une adresse sans numéro ne désigne rien, et se demanderait à tort ; et une panne n'affirme rien (D-070, 10). */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun nothingIsSaidOfWhatCouldNotBeRead() {
        val mute = context.facingMediaStore { null }

        assertThat(runBlocking { states(mute).of(listOf(DocumentRef.Provider("content://media/external/file/1"))) }).isEmpty()
        assertThat(stateOf(DocumentRef.Provider("content://media/external/file/tordue"), mute)).isEqualTo(DocumentState.Missing)
    }

    /** Prêté pour cette fois par une autre appli, il est bien là : le dire introuvable empêcherait de le partager (D-068, 5). */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aDocumentLentFromMediaStoreIsNotADeletedOne() {
        val lent = fickle.shared("$name-prêté.pdf", ByteArray(8))
        try {
            assertThat(stateOf(DocumentRef.Provider(lent))).isEqualTo(DocumentState.AccessLost)
        } finally {
            fickle.unshare(lent)
        }
    }

    /** Ce qui n'entrera pas dans les récents ne se décrit même pas. */
    @Test
    fun onlyWhatWillReopenIsDescribed() {
        val passing = DocumentsContract.buildDocumentUri(fickle.authority, "jamais-donné.pdf")

        runBlocking {
            assertThat(states(context).describeIfAvailable(DocumentRef.Local(local.path))).isEqualTo(DocumentInfo("état.pdf", size = 8))
            assertThat(states(context).describeIfAvailable(DocumentRef.Provider(passing))).isNull()
        }
    }

    /** Une sortie de l'appli : de quoi la supprimer, et sa référence. */
    private fun publish(name: String): Pair<() -> Boolean, DocumentRef> {
        val draft = PublishTargets(context, newClaims(context), suspended = {})
            .open(Destination.AppFolder(), count = 1, CancellationSignal())
            .create(name, PDF_TYPE)
        draft.write(local)
        val file = draft.finish()
        return draft::remove to file.ref
    }

    private fun stateOf(ref: DocumentRef, context: Context = this.context): DocumentState =
        runBlocking { states(context).of(listOf(ref)) }.getValue(ref)

    private fun statesOf(vararg refs: DocumentRef): Map<DocumentRef, DocumentState> =
        runBlocking { states(context).of(refs.toList()) }

    private fun states(context: Context) = DocumentStates(context, access, Documents(this.context, Dispatchers.IO), Dispatchers.IO)

    private companion object {
        /** Interrogé, le muet tiendrait le test. */
        const val STUCK_MILLIS = 30_000L
    }
}
