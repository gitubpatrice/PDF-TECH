package com.pdftech.pdf_tech.ui.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.data.outputs.DocumentClaims
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import com.pdftech.pdf_tech.data.outputs.InterruptedReplacements
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.testing.FickleDocuments
import com.pdftech.pdf_tech.testing.LegacyRoom
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/** Les réponses à un document en suspens (D-063, E8) : le contenu d'avant ne s'oublie qu'une fois à l'abri. */
class HomeViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val documents = FickleDocuments(context.contentResolver)
    private val recovery = PublishTargets.recoveryFolder(context)
    private val room = LegacyRoom(context, "home-view-model-test")

    @Before
    fun leaveADocumentInSuspense() {
        documents.clear()
        recovery.deleteRecursively()
        recovery.mkdirs()
        File(recovery, "remplacement-$ID").writeText("illisible\n")
        File(recovery, "copie-$ID").writeText(BEFORE)
    }

    @After
    fun clean() {
        room.close()
        documents.clear()
        recovery.deleteRecursively()
    }

    @Test
    fun aCopyIsForgottenOnceReadBackElsewhere() {
        val elsewhere = documents.document("Ailleurs.pdf")
        val model = nextStart(local = setOf(documents.authority))

        val answer = answerTo(model) { save(ID, elsewhere) }

        assertThat(answer.problem).isEmpty()
        assertThat(documents.read("Ailleurs.pdf")).isEqualTo(BEFORE.toByteArray())
        assertThat(model.suspended.value).isEmpty()
        assertThat(recovery.list()).isEmpty()
    }

    /** « Remis » à un fournisseur en ligne n'est pas « écrit », et c'est peut-être le seul exemplaire. */
    @Test
    fun aCopyHandedToAnOnlineProviderIsKeptToo() {
        val online = documents.document("Ailleurs.pdf")
        val model = nextStart(local = emptySet())

        val answer = answerTo(model) { save(ID, online) }

        assertThat(answer.problem).containsExactly(uiText(R.string.rescue_handed_over))
        assertThat(documents.read("Ailleurs.pdf")).isEqualTo(BEFORE.toByteArray())
        assertThat(model.suspended.value).hasSize(1)
        assertThat(File(recovery, "copie-$ID").readText()).isEqualTo(BEFORE)
    }

    @Test
    fun aCopyThatCouldNotBeSavedIsKeptAndTheReasonIsSaid() {
        val taken = documents.document("Ailleurs.pdf", "à l'utilisateur".toByteArray())
        val model = nextStart(local = emptySet())

        val answer = answerTo(model) { save(ID, taken) }

        assertThat(answer.problem)
            .containsExactly(uiText(R.string.rescue_not_saved), uiText(R.string.publish_already_there)).inOrder()
        assertThat(model.suspended.value).hasSize(1)
        assertThat(File(recovery, "copie-$ID").readText()).isEqualTo(BEFORE)
    }

    /** Le second appui d'un doigt rapide supprimerait la copie que le premier est en train de remettre. */
    @Test
    fun aSecondAnswerWaitsForTheFirst() {
        val io = StandardTestDispatcher()
        val model = modelOn(io, local = emptySet())

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            model.restore(ID)
            model.delete(ID)
        }
        io.scheduler.advanceUntilIdle()

        assertThat(File(recovery, "copie-$ID").readText()).isEqualTo(BEFORE)
    }

    /** L'accueil, une fois le démarrage passé ; [local], les fournisseurs tenus pour ceux de l'appareil. */
    private fun nextStart(local: Set<String>): HomeViewModel {
        val model = modelOn(Dispatchers.IO, local)
        assertThat(model.suspended.value.map { it.id }).containsExactly(ID)
        return model
    }

    private fun modelOn(io: CoroutineDispatcher, local: Set<String>): HomeViewModel {
        val claims = DocumentClaims()
        val chosen = ChosenDocuments(context, local)
        val replacements = InterruptedReplacements(context, io, claims, chosen)
        if (io == Dispatchers.IO) runBlocking { replacements.settle(replacements.survey()) }
        val publisher = OutputPublisher(
            gate = StartupGate().apply { open() },
            io = io,
            targetOf = PublishTargets(context, claims, replacements::ask, chosen)::open,
            reread = { error("rien ne s'efface") },
            fileOf = { _, _ -> error("rien ne vient du moteur") },
        )
        return HomeViewModel(InterruptedPublications(context, io, claims), replacements, publisher, room.documents())
    }

    /** Appuie comme l'écran, sur le fil principal, puis attend la fin de la réponse. */
    private fun answerTo(model: HomeViewModel, press: HomeViewModel.() -> Unit): RescueAnswer {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { model.press() }
        return runBlocking {
            withTimeout(ANSWER_MILLIS) { model.answers.first { it[ID]?.busy == false }.getValue(ID) }
        }
    }

    private companion object {
        const val ID = "essai"
        const val BEFORE = "le contenu d'avant"
        const val ANSWER_MILLIS = 10_000L
    }
}
