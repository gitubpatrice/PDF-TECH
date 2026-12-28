package com.pdftech.pdf_tech.data.recents

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.security.KeyStoreException
import java.time.Instant

/** Les récents, chiffrés par le vrai Keystore, et ce que donne un Keystore vidé, ou muet (D-065, A5). */
class RecentDocumentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file = File(context.cacheDir, "recents-test.preferences_pb")
    private val scope = CoroutineScope(Dispatchers.IO)
    private lateinit var data: DataStore<Preferences>
    private val recents = listOf(
        RecentDocument(DocumentRef.Provider("content://media/1"), "Relevé été 😀.pdf", 48_213, Instant.ofEpochMilli(9), page = 11),
        RecentDocument(DocumentRef.Local("/documents/a.pdf"), "a.pdf", 0, Instant.ofEpochMilli(3), isFavorite = true),
    )

    @Before
    fun prepare() {
        forgetKey()
        file.delete()
        data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    }

    @After
    fun clean() {
        scope.cancel()
        file.delete()
        forgetKey()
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

        val written = String(file.readBytes(), Charsets.ISO_8859_1)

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

    private fun shelf(cipher: RecentsCipher = RecentsCipher()) =
        RecentDocuments(data, RecentsEntry(cipher), Dispatchers.IO, scope)

    private suspend fun shown(shelf: RecentDocuments = shelf()) = shelf.documents.filterNotNull().first()

    private suspend fun write(documents: List<RecentDocument>) {
        data.edit { RecentsEntry().put(it, documents) }
    }

    private fun forgetKey() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(RecentsCipher.ALIAS)
}
