package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.os.CancellationSignal
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.io.IOException

/** « Tout ou rien, au mieux » (R-18 ; D-063, D1 à D3), contre une destination écrite à la main qui note chaque geste. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutputPublisherTest {
    private val gestures = mutableListOf<String>()
    private val whole = mutableListOf<String>()
    private val gate = StartupGate().apply { open() }

    /** Celui qu'a reçu la dernière destination ouverte. */
    private lateinit var signal: CancellationSignal

    /** Ce que donne la relecture d'une sortie publiée ; rien, si personne ne doit la relire. */
    private var rereading: FileFingerprint? = null
    private val reread = { _: Uri -> checkNotNull(rereading) }

    /** Ce qui arrive au moment d'un geste : « écrire 2 », « finir 1 »… */
    private var incidents = mapOf<String, () -> Unit>()

    @Test
    fun everythingIsWrittenBeforeAnythingIsNamed() = runTest {
        val result = publisher().publish(WORKSPACE, outputs(2), Destination.AppFolder())

        assertThat(gestures)
            .containsExactly("créer 1", "écrire 1", "créer 2", "écrire 2", "finir 1", "finir 2", "fermer").inOrder()
        assertThat((result as PublishResult.Published).files.map { it.name }).containsExactly("1 relu", "2 relu").inOrder()
    }

    @Test
    fun aWriteThatFailsShowsNothingAndRemovesEverything() = runTest {
        incidents = mapOf("écrire 2" to { throw IOException("panne") })

        val result = publisher().publish(WORKSPACE, outputs(3), Destination.AppFolder())

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = emptyList()))
        assertThat(gestures)
            .containsExactly("créer 1", "écrire 1", "créer 2", "écrire 2", "retirer 1", "retirer 2", "fermer").inOrder()
    }

    @Test
    fun aNamingThatFailsRemovesWhatWasAlreadyNamed() = runTest {
        incidents = mapOf("finir 2" to { throw SecurityException("retirée") })

        val result = publisher().publish(WORKSPACE, outputs(2), Destination.AppFolder())

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.AccessLost, left = emptyList()))
        assertThat(gestures.takeLast(3)).containsExactly("retirer 1", "retirer 2", "fermer").inOrder()
    }

    /** Ce qui ne se retire pas est nommé, qu'il refuse ou qu'il lève, et n'empêche pas de retirer les autres. */
    @Test
    fun whatCannotBeRemovedIsNamed() = runTest {
        incidents = mapOf(
            "finir 3" to { throw IOException("panne") },
            "retirer 1" to { throw UnsupportedOperationException("refusé") },
        )

        val result = publisher().publish(WORKSPACE, outputs(3), Destination.AppFolder())

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = listOf("1")))
        assertThat(gestures).containsAtLeast("retirer 1", "retirer 2", "retirer 3").inOrder()
    }

    /** Ce fichier va s'effacer : la porte ne dit « publié » qu'une fois relu le même ; sinon elle retire tout. */
    @Test
    fun aLastCopyIsReadBackBeforeItIsLetGo() = runTest {
        val original = File.createTempFile("original", ".pdf").apply { writeText("entier") }
        val other = File.createTempFile("autre", ".pdf").apply { writeText("coupé") }
        val files = listOf(PrivateFile(original, "a.pdf", "application/pdf"))

        rereading = original.fingerprint()
        val faithful = publisher().publishForGood(files, Destination.AppFolder())
        rereading = other.fingerprint()
        val altered = publisher().publishForGood(files, Destination.AppFolder())

        assertThat(faithful).isInstanceOf(PublishResult.Published::class.java)
        assertThat(altered).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = emptyList()))
        assertThat(gestures.takeLast(3)).containsExactly("finir a.pdf", "retirer a.pdf", "fermer").inOrder()
        listOf(original, other).forEach(File::delete)
    }

    /** Annulée au milieu d'une écriture, la porte s'arrête au morceau suivant, ne laisse rien, et n'en fait pas un échec. */
    @Test
    fun aCancelledPublicationLeavesNothing() = runTest {
        lateinit var publishing: Job
        var result: PublishResult? = null
        incidents = mapOf("écrire 2" to { publishing.cancel() })

        publishing = launch { result = publisher().publish(WORKSPACE, outputs(3), Destination.AppFolder()) }
        publishing.join()

        assertThat(result).isNull()
        assertThat(whole).containsExactly("1")
        assertThat(gestures)
            .containsExactly("créer 1", "écrire 1", "créer 2", "écrire 2", "retirer 1", "retirer 2", "fermer").inOrder()
    }

    /** Annulée pendant que la destination s'ouvre, l'écran n'a rien à en dire. */
    @Test
    fun aCancelledOpeningIsNotAFailure() = runTest {
        lateinit var publishing: Job
        var result: PublishResult? = null
        val opening = OutputPublisher(gate, StandardTestDispatcher(testScheduler), { _, _, _ ->
            publishing.cancel()
            throw IOException("coupé")
        }, reread) { _, output -> File(output.name) }

        publishing = launch { result = opening.publish(WORKSPACE, outputs(1), Destination.AppFolder()) }
        publishing.join()

        assertThat(result).isNull()
    }

    /** Annulée, elle se tait d'ordinaire ; mais un fichier tronqué qui reste, personne d'autre ne le dirait. */
    @Test
    fun aCancelledPublicationStillNamesWhatItCouldNotRemove() = runTest {
        lateinit var publishing: Job
        var result: PublishResult? = null
        incidents = mapOf(
            "écrire 1" to { publishing.cancel() },
            "retirer 1" to { throw UnsupportedOperationException("refusé") },
        )

        publishing = launch { result = publisher().publish(WORKSPACE, outputs(1), Destination.AppFolder()) }
        publishing.join()

        assertThat((result as PublishResult.NotPublished).left).containsExactly("1")
    }

    /** Le signal est celui que reçoit un fournisseur : l'annuler une fois tout remis couperait peut-être son envoi. */
    @Test
    fun aPublicationThatEndsLeavesItsSignalAlone() = runTest {
        publisher().publish(WORKSPACE, outputs(1), Destination.AppFolder())

        assertThat(signal.isCanceled).isFalse()
    }

    /** Annulée au dernier geste, il est trop tard : l'appelant apprend que ses fichiers sont là. */
    @Test
    fun aCancellationThatComesTooLateSaysWhatIsPublished() = runTest {
        lateinit var publishing: Job
        var result: PublishResult? = null
        incidents = mapOf("finir 2" to { publishing.cancel() })

        publishing = launch { result = publisher().publish(WORKSPACE, outputs(2), Destination.AppFolder()) }
        publishing.join()

        assertThat((result as PublishResult.Published).files.map { it.name }).containsExactly("1 relu", "2 relu").inOrder()
        assertThat(gestures.takeLast(3)).containsExactly("finir 1", "finir 2", "fermer").inOrder()
    }

    /** Une destination qui ne s'ouvre pas (un journal qui ne s'écrit pas, disque plein) est un échec comme un autre. */
    @Test
    fun aDestinationThatDoesNotOpenIsAProblemNotACrash() = runTest {
        val broken = OutputPublisher(
            gate = gate,
            io = StandardTestDispatcher(testScheduler),
            targetOf = { _, _, _ -> throw IOException("panne") },
            reread = reread,
            fileOf = { _, output -> File(output.name) },
        )

        val result = broken.publish(WORKSPACE, outputs(1), Destination.AppFolder())

        assertThat(result).isEqualTo(PublishResult.NotPublished(PublishProblem.Other, left = emptyList()))
    }

    @Test
    fun aPublicationWaitsForTheStartupGate() = runTest {
        val closed = StartupGate()
        val publishing = async { publisher(closed).publish(WORKSPACE, outputs(1), Destination.AppFolder()) }
        runCurrent()

        assertThat(gestures).isEmpty()
        publishing.cancelAndJoin()
    }

    private fun TestScope.publisher(gate: StartupGate = this@OutputPublisherTest.gate) =
        OutputPublisher(gate, StandardTestDispatcher(testScheduler), ::openNoting, reread) { _, output -> File(output.name) }

    @Suppress("UNUSED_PARAMETER")
    private fun openNoting(destination: Destination, count: Int, cancellation: CancellationSignal): PublishTarget {
        signal = cancellation
        return NotingTarget()
    }

    private fun outputs(count: Int) = (1..count).map { NamedOutput(OutputFile("sortie-$it", OutputKind.PDF), "$it") }

    private fun gesture(gesture: String) {
        gestures += gesture
        incidents[gesture]?.invoke()
    }

    private inner class NotingTarget : PublishTarget {
        override fun create(name: String, mimeType: String): Draft {
            gesture("créer $name")
            return NotingDraft(name)
        }

        override fun close() = gesture("fermer")
    }

    private inner class NotingDraft(override val name: String) : Draft {
        override fun write(source: File) {
            gesture("écrire $name")
            signal.throwIfCanceled()
            whole += name
        }

        override fun finish(): PublishedFile {
            gesture("finir $name")
            return PublishedFile(Uri.EMPTY, "$name relu")
        }

        override fun remove(): Boolean {
            gesture("retirer $name")
            return true
        }
    }

    private companion object {
        val WORKSPACE = WorkspaceRef("essai")
    }
}
