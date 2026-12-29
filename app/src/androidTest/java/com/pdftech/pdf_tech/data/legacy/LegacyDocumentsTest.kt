package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.testing.LegacyRoom
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyStoreException
import java.time.Instant

/** Les documents de la 1.x, sortis pour de vrai dans `Documents/PDF Tech/` (D-065, C). */
class LegacyDocumentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val published = PublicFiles("PDF Tech")
    private lateinit var room: LegacyRoom

    @Before
    fun prepare() {
        allowSharedStorage()
        published.clear(startingWith = NAME)
        room = LegacyRoom(context, "legacy-documents-test")
    }

    @After
    fun clean() {
        room.close()
        published.clear(startingWith = NAME)
    }

    /** Déplacé, il est chez l'utilisateur, plus chez nous ; et le récent s'y rouvre. */
    @Test
    fun aMovedDocumentIsPublished_followedAndErased() = runBlocking<Unit> {
        val file = write("${NAME}fusion_1.pdf")
        remember(file)
        val documents = room.documents()
        documents.refresh()

        val move = documents.move(checkNotNull(documents.documents.value).single())

        assertThat(move).isEqualTo(LegacyMove.Moved)
        assertThat(published.read("${NAME}fusion_1.pdf")).isEqualTo(CONTENT)
        assertThat(file.exists()).isFalse()
        assertThat(documents.documents.value).isEmpty()
        assertThat(reopened(recents().single().ref)).isEqualTo(CONTENT)
    }

    @Test
    fun aFolderOfImagesKeepsItsFolder() = runBlocking<Unit> {
        val folder = "${NAME}plan_images_1764856931123"
        write("$folder/page_1.png")
        write("$folder/page_2.png")
        val documents = room.documents()
        documents.refresh()

        val move = documents.move(checkNotNull(documents.documents.value).single())

        assertThat(move).isEqualTo(LegacyMove.Moved)
        assertThat(published.names()).containsAtLeast("$folder/page_1.png", "$folder/page_2.png")
        assertThat(room.outputs.list()).isEmpty()
    }

    /** Le dossier privé l'acceptait ; habillé pour sa copie, ce nom dépasserait les 255 octets d'un fichier. */
    @Test
    fun aNameTooLongForItsCopyIsCut() = runBlocking<Unit> {
        write(NAME.padEnd(LONG_NAME - 4, 'a') + ".pdf")
        val documents = room.documents()
        documents.refresh()

        val move = documents.move(checkNotNull(documents.documents.value).single())

        assertThat(move).isEqualTo(LegacyMove.Moved)
        val cut = published.names().single { it.startsWith(NAME) }
        assertThat(cut).hasLength(FileNames.MAX_BYTES)
        assertThat(cut).endsWith("a.pdf")
    }

    /** L'original est peut-être le seul exemplaire : la moindre différence le garde, et rien ne reste de la copie. */
    @Test
    fun aCopyThatReadsBackDifferentlyIsWithdrawn_andTheOriginalStays() = runBlocking<Unit> {
        val file = write("${NAME}abîmé.pdf")
        remember(file)
        val documents = room.documents(reread = { FileFingerprint(size = 0, sha256 = "0".repeat(64)) })
        documents.refresh()

        val move = documents.move(checkNotNull(documents.documents.value).single())

        assertThat(move).isEqualTo(LegacyMove.Refused(PublishResult.NotPublished(PublishProblem.Other, left = emptyList())))
        assertThat(file.readBytes()).isEqualTo(CONTENT)
        assertThat(published.names().filter { it.contains("abîmé") }).isEmpty()
        assertThat(recents().single().ref).isEqualTo(DocumentRef.Local(file.path))
    }

    /** Les récents ne peuvent pas suivre : l'original reste là où ils le cherchent. */
    @Test
    fun whenTheRecentsCannotFollow_theOriginalStays() = runBlocking<Unit> {
        val file = write("${NAME}suivi.pdf")
        remember(file)
        val documents = room.documents(RecentsCipher { throw KeyStoreException("le Keystore ne répond pas") })
        documents.refresh()

        val move = documents.move(checkNotNull(documents.documents.value).single())

        assertThat(move).isEqualTo(LegacyMove.Copied)
        assertThat(file.exists()).isTrue()
        assertThat(published.read("${NAME}suivi.pdf")).isEqualTo(CONTENT)
    }

    @Test
    fun aDeletedDocumentLeavesNoTrace() = runBlocking<Unit> {
        val file = write("${NAME}à-jeter.pdf")
        write("${NAME}à-garder.pdf")
        remember(file)
        val documents = room.documents()
        documents.refresh()

        assertThat(documents.delete(checkNotNull(documents.documents.value).single { it.name.endsWith("jeter.pdf") })).isTrue()

        assertThat(checkNotNull(documents.documents.value).map(LegacyDocument::name)).containsExactly("${NAME}à-garder.pdf")
        assertThat(recents()).isEmpty()
    }

    /** Ce que l'accueil propose, une fois ; après « Plus tard », il le dit encore, sans insister. */
    @Test
    fun theOfferCountsWhatIsLeft_andRemembersLater() = runBlocking<Unit> {
        write("${NAME}un.pdf")
        write("${NAME}deux.pdf")
        val documents = room.documents()
        assertThat(documents.offer.value).isNull()
        documents.refresh()
        val size = 2L * CONTENT.size
        assertThat(documents.offer.filterNotNull().first()).isEqualTo(LegacyOffer(2, size, isPostponed = false))

        documents.postpone()

        val next = room.documents().apply { refresh() }
        assertThat(next.offer.filterNotNull().first()).isEqualTo(LegacyOffer(2, size, isPostponed = true))
        checkNotNull(next.documents.value).forEach { next.delete(it) }
        assertThat(next.offer.first { it == null }).isNull()
    }

    private fun write(name: String) = room.write(name, CONTENT)

    private suspend fun remember(file: File) {
        val recent = RecentDocument(DocumentRef.Local(file.path), DocumentInfo(file.name, file.length()), Instant.ofEpochMilli(1))
        room.data.edit { RecentsEntry().put(it, listOf(recent)) }
    }

    private suspend fun recents() = RecentsEntry().of(room.data.data.first())

    /** Ce que la visionneuse y lira, dans une autre vie de l'appli. */
    private fun reopened(ref: DocumentRef): ByteArray = when (ref) {
        is DocumentRef.Local -> File(ref.path).readBytes()
        is DocumentRef.Provider ->
            checkNotNull(context.contentResolver.openInputStream(Uri.parse(ref.uri))).use { it.readBytes() }
    }

    private companion object {
        const val LONG_NAME = 250
        const val NAME = "reprise-"
        val CONTENT = "%PDF-1.7 essai".toByteArray()
    }
}
