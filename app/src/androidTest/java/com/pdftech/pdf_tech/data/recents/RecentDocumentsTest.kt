package com.pdftech.pdf_tech.data.recents

import android.content.Context
import android.os.Build
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.FickleProvider.Mood
import com.pdftech.pdf_tech.testing.TestStore
import com.pdftech.pdf_tech.testing.facingMediaStore
import com.pdftech.pdf_tech.testing.giveBackAllAccess
import com.pdftech.pdf_tech.testing.newRecents
import com.pdftech.pdf_tech.testing.recentsShown
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.security.KeyStoreException
import java.time.Instant
import java.util.concurrent.CountDownLatch

/** Les récents, chiffrés par le vrai Keystore, et ce que donne un Keystore vidé, ou muet (D-065, A5). */
class RecentDocumentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = TestStore(context)
    private val data = store.data
    private val access = DocumentAccess(context)
    private val documents = FickleDocuments(context.contentResolver)
    private val here = File(context.filesDir, "ici.pdf")
    private val recents = listOf(
        RecentDocument(
            DocumentRef.Provider("content://media/1"),
            DocumentInfo("Relevé été 😀.pdf", 48_213),
            Instant.ofEpochMilli(9),
            page = 11,
        ),
        RecentDocument(DocumentRef.Local("/documents/a.pdf"), NOTHING_SAID, Instant.ofEpochMilli(3), isFavorite = true),
    )

    @Before
    fun prepare() {
        forgetKey()
        documents.clear()
        here.writeText("%PDF-1.4")
    }

    @After
    fun clean() {
        store.close()
        here.delete()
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
        listOf("Relevé", "documents", "content://").forEach { assertThat(written).doesNotContain(it) }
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

    /** Une panne passagère ne dit pas qu'il n'y a aucun document (D-070, 12), et n'écrit rien : au retour du Keystore, tout est là. */
    @Test
    fun aSilentKeystoreErasesNothing() = runBlocking<Unit> {
        write(recents)
        val silent = shelf(RecentsCipher { throw KeyStoreException("le Keystore ne répond pas") })

        assertThat(withTimeoutOrNull(QUIET_MILLIS) { shown(silent) }).isNull()
        assertThat(silent.forget(recents[0].ref)).isFalse()

        assertThat(shown()).containsExactlyElementsIn(recents).inOrder()
    }

    /** Jusqu'à Android 11, une panne se dit « pas de clé », comme une clé perdue. */
    @Test
    fun aKeystoreThatDeniesItsKeyErasesNothing() = runBlocking<Unit> {
        write(recents)
        val denying = shelf(RecentsCipher(::emptyKeyStore))

        assertThat(withTimeoutOrNull(QUIET_MILLIS) { shown(denying) }).isNull()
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

    /** Le dernier dossier confié se garde, sans que son nom se lise, et tient sa permission jusqu'au suivant (D-069, 6). */
    @Test(timeout = STUCK_MILLIS)
    fun theLastFolderIsKeptUntilTheNext() = runBlocking<Unit> {
        documents.document("a.pdf")
        val folder = DocumentRef.Provider(Place.Tree.chosen(documents.grantTree()).uri)
        val other = DocumentRef.Provider(documents.document("autre.pdf"))
        val shelf = shelf()

        shelf.choose(folder).join()

        assertThat(shelf().folder.filterNotNull().first()).isEqualTo(ChosenFolder(folder, "racine"))
        assertThat(String(store.file.readBytes(), Charsets.ISO_8859_1)).doesNotContain("racine")
        // Ni un récent qui s'en va, ni le démarrage suivant ne la rendent.
        shelf.add(other).join()
        assertThat(shelf.forget(other)).isTrue()
        shelf().giveBackForgottenAccess()
        assertThat(granted()).containsExactly(documents.tree)

        // Un autre : jusqu'à Android 10, une permission rendue ne se reprend pas.
        val next = DocumentRef.Provider(documents.document("suivant.pdf"))
        shelf.choose(next).join()
        assertThat(granted()).containsExactly(next.address)
    }

    /** Un document du dossier est dans les récents : la permission du dossier, qui est la sienne, reste. */
    @Test
    fun aRecentOfAnOldFolderKeepsItsAccess() = runBlocking<Unit> {
        documents.document("a.pdf")
        val folder = Place.Tree.chosen(documents.grantTree())
        val inside = DocumentRef.Provider(DocumentsContract.buildDocumentUriUsingTree(folder.address, "a.pdf"))
        val other = DocumentRef.Provider(documents.document("autre.pdf"))
        val shelf = shelf()
        shelf.choose(DocumentRef.Provider(folder.uri)).join()
        shelf.add(inside).join()

        shelf.choose(other).join()

        assertThat(granted()).containsExactly(documents.tree, other.address)
        assertThat(shown(shelf).map(RecentDocument::ref)).containsExactly(inside)
    }

    /** Scellé par la même clé, le dossier ne passe pas pour les récents. */
    @Test
    fun whatIsSealedForOneUseIsNotReadForAnother() = runBlocking<Unit> {
        data.edit { RecentsEntry().putFolder(it, ChosenFolder(DocumentRef.Provider("content://essai"), "Reçus")) }

        data.edit { it[byteArrayPreferencesKey("recents")] = checkNotNull(it[byteArrayPreferencesKey("folder")]) }

        assertThat(shown()).isEmpty()
        assertThat(shelf().forget(recents[0].ref)).isTrue()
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

    @Test
    fun anOpenedDocumentIsNotedWithWhatItsProviderSays() = runBlocking<Unit> {
        val document = documents.document("Contrat.pdf", "contenu".toByteArray())
        val ref = DocumentRef.Provider(document)

        val shelf = shelf()

        val noted = recentsShown(shelf, ref).single()

        assertThat(noted.ref).isEqualTo(ref)
        assertThat(noted.info).isEqualTo(DocumentInfo("Contrat.pdf", size = 7))
        assertThat(granted()).containsExactly(document)

        // Le récent seul la tenait encore : celui qui l'a noté l'a lâchée, ou la lâche.
        assertThat(shelf.forget(ref)).isTrue()
        withTimeout(LET_GO_MILLIS) { while (granted().isNotEmpty()) delay(POLL_MILLIS) }
    }

    /**
     * Ouvert avant l'autre, il reste derrière lui, même si son fournisseur se tait longtemps ; et l'outil qui l'a ouvert ne
     * l'attend pas.
     */
    @Test(timeout = STUCK_MILLIS)
    fun aSilentProviderHoldsNobody_andDocumentsKeepTheirOrder() = runBlocking<Unit> {
        val slow = documents.document("en ligne.pdf")
        documents.mood(Mood.NeverDescribes)
        val shelf = shelf()

        shelf.add(DocumentRef.Provider(slow))
        assertThat(granted()).containsExactly(slow)
        recentsShown(shelf, DocumentRef.Local(here.path))
        documents.mood(Mood.Obliging)

        val both = shelf.documents.filterNotNull().first { it.size == 2 }
        assertThat(both.map(RecentDocument::ref)).containsExactly(DocumentRef.Local(here.path), DocumentRef.Provider(slow)).inOrder()
    }

    /** Le Keystore muet, le document s'ouvre quand même, et sa permission est tenue. */
    @Test(timeout = STUCK_MILLIS)
    fun aKeystoreThatHangsHoldsNobody() = runBlocking<Unit> {
        val document = documents.document("a.pdf")
        val answer = CountDownLatch(1)
        val hanging = shelf(RecentsCipher { answer.await().let { throw KeyStoreException("trop tard") } })

        try {
            hanging.add(DocumentRef.Provider(document))
            assertThat(granted()).containsExactly(document)
        } finally {
            answer.countDown()
        }
    }

    /** Reçu pour cette fois seulement, il ne se rouvrirait pas : ni récent, ni favori. */
    @Test
    fun aDocumentThatWillNotReopenIsNeitherNotedNorAFavorite() = runBlocking<Unit> {
        val passing = DocumentRef.Provider(DocumentsContract.buildDocumentUri(documents.authority, "jamais-donné.pdf"))
        val shelf = shelf()

        assertThat(shelf.favor(passing, isFavorite = true)).isEqualTo(FavoriteAnswer.NotKept)

        assertThat(shown(shelf)).isEmpty()
    }

    /** L'étoile de l'écran d'un document vaut aussi pour celui qui n'était pas encore dans la liste. */
    @Test
    fun aFavoriteEntersTheListFirst_untilThereAreTooMany() = runBlocking<Unit> {
        val ref = DocumentRef.Local(here.path)
        val shelf = shelf()

        assertThat(shelf.favor(ref, isFavorite = true)).isEqualTo(FavoriteAnswer.Done)
        assertThat(RecentsEntry().of(data.data.first()).map { it.ref to it.isFavorite }).containsExactly(ref to true)

        val many = List(MAX_FAVORITES) { recents[1].copy(ref = DocumentRef.Local("/documents/$it.pdf")) }
        write(many + recents[0])
        assertThat(shelf().favor(recents[0].ref, isFavorite = true)).isEqualTo(FavoriteAnswer.Full)
        assertThat(shown().last()).isEqualTo(recents[0])
    }

    /** Le Keystore se tait au moment d'écrire : l'étoile ne se dit pas allumée. */
    @Test
    fun aFavoriteThatCouldNotBeWrittenSaysSo() = runBlocking<Unit> {
        write(recents)
        // La liste où il se cherche, celle qui se change, puis l'écriture.
        var asked = 0
        val failing = shelf(
            RecentsCipher {
                if (asked++ == 2) throw KeyStoreException("le Keystore ne répond pas")
                androidKeyStore()
            },
        )

        assertThat(failing.favor(recents[0].ref, isFavorite = true)).isEqualTo(FavoriteAnswer.NotWritten)
    }

    /** MediaStore n'a pas su répondre : rien ne dit que ce document ne se rouvrirait pas (D-071, 5). */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    fun aFavoriteOfWhichNothingIsKnownIsNotSaidLost() = runBlocking<Unit> {
        val unsure = newRecents(context.facingMediaStore { null }, store, access = access)

        val answer = unsure.favor(DocumentRef.Provider("content://media/external/file/1"), isFavorite = true)

        assertThat(answer).isEqualTo(FavoriteAnswer.NotWritten)
    }

    /** La liste n'attend pas les états ; ils se cherchent de nouveau quand l'utilisateur revient. */
    @Test(timeout = STUCK_MILLIS)
    fun theListComesFirst_thenWhatBecameOfEach() = runBlocking<Unit> {
        write(listOf(recents[1].copy(ref = DocumentRef.Local(here.path))))
        val checks = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val seen = Channel<DocumentState?>(Channel.UNLIMITED)
        val watching = launch { shelf().watch(checks).collect { seen.send(it.single().state) } }

        assertThat(seen.receive()).isNull()
        assertThat(seen.receive()).isEqualTo(DocumentState.Available)
        here.delete()
        checks.emit(Unit)
        assertThat(seen.receive()).isEqualTo(DocumentState.Available)
        assertThat(seen.receive()).isEqualTo(DocumentState.Missing)
        watching.cancel()
    }

    private fun granted() = context.contentResolver.persistedUriPermissions.map { it.uri }

    private fun shelf(cipher: RecentsCipher = RecentsCipher()) =
        newRecents(context, store, cipher, access)

    /** Ce que montre [shelf]. Une panne retient la liste : sans borne, le test se figerait au lieu d'échouer. */
    private suspend fun shown(shelf: RecentDocuments = shelf()) =
        withTimeout(SHOWN_MILLIS) { shelf.documents.filterNotNull().first() }

    private suspend fun write(documents: List<RecentDocument>) {
        data.edit { RecentsEntry().put(it, documents) }
    }

    private fun forgetKey() = androidKeyStore().deleteEntry(RecentsCipher.ALIAS)

    private fun androidKeyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun emptyKeyStore() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }

    private companion object {
        val NOTHING_SAID = DocumentInfo(name = null, size = null)

        /** Un appel qui attendrait un muet ne s'interrompt pas de lui-même. */
        const val STUCK_MILLIS = 30_000L
        const val LET_GO_MILLIS = 5_000L
        const val SHOWN_MILLIS = 10_000L

        /** De quoi lire une liste, si elle se lisait. */
        const val QUIET_MILLIS = 1_000L
        const val POLL_MILLIS = 20L
    }
}
