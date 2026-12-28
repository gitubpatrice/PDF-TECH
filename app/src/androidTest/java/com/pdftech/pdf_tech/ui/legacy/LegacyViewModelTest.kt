package com.pdftech.pdf_tech.ui.legacy

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.quantityText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.testing.LegacyRoom
import com.pdftech.pdf_tech.testing.PublicFiles
import com.pdftech.pdf_tech.testing.allowSharedStorage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Déplacer les documents de la 1.x l'un après l'autre (D-065, C) : ce qui ne part pas seul, et ce qui arrête tout. */
class LegacyViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val published = PublicFiles("PDF Tech")
    private lateinit var room: LegacyRoom

    @Before
    fun prepare() {
        allowSharedStorage()
        published.clear(startingWith = NAME)
        room = LegacyRoom(context, "legacy-view-model-test")
        for (name in listOf(FIRST, SECOND, DECRYPTED)) room.write(name, name.toByteArray())
    }

    @After
    fun clean() {
        room.close()
        published.clear(startingWith = NAME)
    }

    /** Lisible par toute appli une fois sorti : un document déchiffré ne part que si on le demande, lui. */
    @Test
    fun moveAllLeavesTheDecryptedOnes() {
        val model = modelOf(room.documents())

        work(model) { moveAll() }

        assertThat(namesIn(model)).containsExactly(DECRYPTED)
        assertThat(published.names()).containsAtLeast(FIRST, SECOND)
        assertThat(model.report.value).isEqualTo(LegacyReport(done = listOf(quantityText(R.plurals.legacy_moved, 2))))
    }

    /** Plus de place pour l'un, plus de place pour les autres : inutile de les essayer. */
    @Test
    fun aProblemThatIsEveryonesStopsAtTheFirst() {
        val tries = AtomicInteger()
        val model = modelOf(
            room.documentsRefused {
                tries.incrementAndGet()
                ErrnoException("write", OsConstants.ENOSPC)
            },
        )

        work(model) { moveAll() }

        assertThat(tries.get()).isEqualTo(1)
        assertThat(namesIn(model)).containsExactly(FIRST, SECOND, DECRYPTED)
        assertThat(model.report.value.problem)
            .containsExactly(quantityText(R.plurals.legacy_refused, 2), uiText(R.string.failure_storage_full)).inOrder()
    }

    /** Arrêté juste après la publication du premier : il est déplacé, et dit comme tel ; le second n'a pas bougé. */
    @Test
    fun aStopKeepsWhatIsDone() {
        lateinit var model: LegacyViewModel
        val chosen = ChosenDocuments(context)
        model = modelOf(
            room.documents(
                reread = { uri ->
                    model.stop()
                    chosen.fingerprintOf(uri)
                },
            ),
        )

        work(model) { moveAll() }

        assertThat(namesIn(model)).hasSize(2)
        assertThat(published.names().filter { it.startsWith(NAME) }).hasSize(1)
        assertThat(model.report.value).isEqualTo(LegacyReport(done = listOf(quantityText(R.plurals.legacy_moved, 1))))
    }

    @Test
    fun aDeletedDocumentLeavesTheList() {
        val model = modelOf(room.documents())

        work(model) { delete(documents.value!!.single { it.name == FIRST }) }

        assertThat(namesIn(model)).containsExactly(SECOND, DECRYPTED)
        assertThat(model.report.value).isEqualTo(LegacyReport())
    }

    private fun modelOf(documents: LegacyDocuments): LegacyViewModel {
        runBlocking { documents.refresh() }
        return LegacyViewModel(documents)
    }

    /** Appuie comme l'écran, sur le fil principal, puis attend la fin du travail. */
    private fun work(model: LegacyViewModel, press: LegacyViewModel.() -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { model.press() }
        runBlocking { withTimeout(WORK_MILLIS) { model.progress.first { it == null } } }
    }

    private fun namesIn(model: LegacyViewModel) = model.documents.value!!.map(LegacyDocument::name)

    private companion object {
        const val NAME = "deplacement-"
        const val FIRST = "${NAME}un.pdf"
        const val SECOND = "${NAME}deux.pdf"
        const val DECRYPTED = "dechiffre_1764856931123.pdf"
        const val WORK_MILLIS = 15_000L
    }
}
