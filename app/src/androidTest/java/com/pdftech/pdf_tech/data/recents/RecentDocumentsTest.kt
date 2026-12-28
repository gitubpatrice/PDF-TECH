package com.pdftech.pdf_tech.data.recents

import android.content.Context
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.security.KeyStore
import java.security.KeyStoreException
import java.time.Instant

/** Les récents, chiffrés par le vrai Keystore, et ce que donne un Keystore vidé, ou muet (D-065, A5). */
class RecentDocumentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val data = store.data
    private val access = DocumentAccess(context)
    private val documents = FickleDocuments(context.contentResolver)
    private val recents = listOf(
        RecentDocument(DocumentRef.Provider("content://media/1"), "Relevé été 😀.pdf", 48_213, Instant.ofEpochMilli(9), page = 11),
        RecentDocument(DocumentRef.Local("/documents/a.pdf"), "a.pdf", 0, Instant.ofEpochMilli(3), isFavorite = true),
    )

    @Before
    fun prepare() {
        forgetKey()
        documents.clear()
    }

    @After
    fun clean() {
        store.close()
        forgetKey()
        documents.clear()
        giveBackAllAccess(context)
    }

    @Test
    fun whatIsWrittenIsReadBack() = runBlocking<Unit> {
        write(recents)

        assertThat(shown()).containsExactlyElementsIn(recents).inOrder()
    }

    /** Le README de la 1.x le promettait : ni nom, ni chemin dans le fichier. */
    @Test
    fun theFileShowsNoName() = runBlocking {
        write(recents)

        val written = String(store.file.readBytes(), Charsets.ISO_8859_1)

        assertThat(written).contains("recents")
        listOf("a.pdf", "documents", "content://").forEach { assertThat(written).doesNotContain(it) }
    }

    @Test
    fun aMovedDocumentIsFoundAtItsNewPlace_andAForgottenOneIsGone() = runBlocking<Unit> {
        write(recents)
        val home = DocumentRef.Provider("content://media/2")

        assertThat(shelf().move(recents[1].ref, home)).isTrue()
        assertThat(shelf().forget(recents[0].ref)).isTrue()

        assertThat(shown()).containsExactly(recents[1].copy(ref = home))
    }

    /** La clé partie, plus rien ne les relira : la liste repart, au lieu de rester muette pour toujours. */
    @Test
    fun aLostKeyStartsAgainFromNothing() = runBlocking<Unit> {
        write(recents)
        forgetKey()

        assertThat(shown()).isEmpty()
        assertThat(shelf().forget(recents[0].ref)).isTrue()
        write(recents.take(1))

        assertThat(shown()).containsExactly(recents[0])
    }

    /** Un contenu d'une autre clé, ou coupé, ne s'authentifie pas : une liste vide, qui se réécrit. */
    @Test
    fun aContentThatIsNotOursReadsAsNothing() = runBlocking<Unit> {
        write(recents)
        val key = byteArrayPreferencesKey("recents")
        val sealed = checkNotNull(data.data.first()[key])

        for (altered in listOf(sealed.copyOf(5), sealed.copyOf(sealed.size - 1), sealed.also { it[20]++ })) {
            data.edit { it[key] = altered }
            assertThat(shown()).isEmpty()
            assertThat(shelf().forget(recents[0].ref)).isTrue()
        }
    }

    /** Une panne passagère montre une liste vide, mais n'écrit rien : au retour du Keystore, tout est là. */
    @Test
    fun aSilentKeystoreErasesNothing() = runBlocking<Unit> {
        write(recents)
        val silent = shelf(RecentsCipher { throw KeyStoreException("le Keystore ne répond pas") })

        assertThat(shown(silent)).isEmpty()
        assertThat(silent.forget(recents[0].ref)).isFalse()

        assertThat(shown()).containsExactlyElementsIn(recents).inOrder()
    }

    /** Jusqu'à Android 11, une panne se dit « pas de clé », comme une clé perdue. */
    @Test
    fun aKeystoreThatDeniesItsKeyErasesNothing() = runBlocking<Unit> {
        write(recents)
        val denying = shelf(RecentsCipher(::emptyKeyStore))

        assertThat(shown(denying)).isEmpty()
        assertThat(denying.forget(recents[0].ref)).isFalse()

        assertThat(shown()).containsExactlyElementsIn(recents).inOrder()
    }

    /** La panne finit pendant qu'on cherche à savoir : la clé est là, elle n'est pas perdue. */
    @Test
    fun aKeystoreThatRecoversInTimeIsReadFrom() = runBlocking<Unit> {
        write(recents)
        var asked = 0
        val recovering = shelf(RecentsCipher { if (asked++ == 0) emptyKeyStore() else androidKeyStore() })

        assertThat(shown(recovering)).containsExactlyElementsIn(recents).inOrder()
    }

    /** Un récent garde la permission de son document jusqu'à ce qu'il parte ; ce que rien ne tient repart au démarrage. */
    @Test
    fun aRecentKeepsItsAccessUntilItLeaves() = runBlocking<Unit> {
        val kept = documents.document("gardé.pdf")
        val forgotten = documents.document("oublié.pdf")
        // D'une vie précédente, morte sans rien rendre.
        DocumentAccess(context).run { listOf(kept, forgotten).forEach(::hold) }
        val recent = recents[0].copy(ref = DocumentRef.Provider(kept.toString()))
        write(listOf(recent))
        val shelf = shelf()

        shelf.giveBackForgottenAccess()
        assertThat(granted()).containsExactly(kept)

        assertThat(shelf.forget(recent.ref)).isTrue()
        assertThat(granted()).isEmpty()
    }

    /** Illisibles, les récents tiennent peut-être tout : rien ne se rend, et rien ne se rendra non plus après une publication. */
    @Test
    fun unreadableRecentsCostNoAccess() = runBlocking<Unit> {
        write(recents)
        val document = documents.document("d'un récent.pdf")
        DocumentAccess(context).hold(document)
        val denying = shelf(RecentsCipher(::emptyKeyStore))

        assertThrows(KeyStoreException::class.java) { runBlocking { denying.giveBackForgottenAccess() } }
        access.hold(document)
        access.letGo(document)

        assertThat(granted()).containsExactly(document)
    }

    private fun granted() = context.contentResolver.persistedUriPermissions.map { it.uri }

    private fun shelf(cipher: RecentsCipher = RecentsCipher()) =
        RecentDocuments(data, RecentsEntry(cipher), access, Dispatchers.IO, store.scope)

    private suspend fun shown(shelf: RecentDocuments = shelf()) = shelf.documents.filterNotNull().first()

    private suspend fun write(documents: List<RecentDocument>) {
        data.edit { RecentsEntry().put(it, documents) }
    }

    private fun forgetKey() = androidKeyStore().deleteEntry(RecentsCipher.ALIAS)

    private fun androidKeyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun emptyKeyStore() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
}
