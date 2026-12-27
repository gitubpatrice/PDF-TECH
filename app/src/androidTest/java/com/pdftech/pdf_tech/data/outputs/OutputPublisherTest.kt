package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.core.StartupGate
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

    /** Annulée au milieu d'une écriture, la porte s'arrête au morceau suivant, et ne laisse rien. */
    @Test
    fun aCancelledPublicationLeavesNothing() = runTest {
        lateinit var publishing: Job
        incidents = mapOf("écrire 2" to { publishing.cancel() })

        publishing = launch { publisher().publish(WORKSPACE, outputs(3), Destination.AppFolder()) }
        publishing.join()

        assertThat(publishing.isCancelled).isTrue()
        assertThat(whole).containsExactly("1")
        assertThat(gestures)
            .containsExactly("créer 1", "écrire 1", "créer 2", "écrire 2", "retirer 1", "retirer 2", "fermer").inOrder()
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
        val broken = OutputPublisher(gate, StandardTestDispatcher(testScheduler), { _, _ -> throw IOException("panne") }) { _, output ->
            File(output.name)
        }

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
        OutputPublisher(gate, StandardTestDispatcher(testScheduler), { _, _ -> NotingTarget() }) { _, output -> File(output.name) }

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
        override fun write(source: File, checkpoint: () -> Unit) {
            gesture("écrire $name")
            checkpoint()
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
