package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Les entrées de l'appli et leur copie (docs/03-ARCHITECTURE.md §3 et §6, D-057) : la source n'ouvre que ce que la
 * demande nomme, une fois par plan ; l'appli ne garde aucun descripteur ; le moteur refuse une entrée en écriture,
 * copie un fichier comme un tube ou une paire de sockets, la referme dès la copie faite, et lit l'annulation pendant
 * qu'un tube ne donne rien ([FrontierHarness]).
 */
internal class InputsTest : FrontierHarness() {

    /**
     * L'entrée d'une demande est une place dans la liste de l'appli : la première de la demande peut être la seconde.
     * Elle est ouverte une fois par plan : `run` reprend la copie de `check`.
     */
    @Test
    fun theAppOpensTheInputTheRequestNamesOncePerPlan() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }

        assertThat(outcome(request(Probe.DONE, InputRef(1)), opener)).isInstanceOf(Outcome.Done::class.java)
        assertThat(asked).containsExactly(InputRef(1))
    }

    /** La source n'ouvre que ce que la demande nomme : le reste est une erreur de programmation, l'ouvreur n'est pas appelé. */
    @Test
    fun aSourceOpensNoInputTheRequestDoesNotName() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val source = InputSource(listOf(InputRef(0))) { input ->
            asked += input
            InputOpening.Unavailable(InputProblem.NOT_FOUND)
        }

        assertThrows(IllegalArgumentException::class.java) { source.open(1) }
        assertThat(asked).isEmpty()
    }

    @Test
    fun aClosedInputSourceOpensNothingMore() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val source = InputSource(listOf(InputRef(0))) { input ->
            asked += input
            InputOpening.Unavailable(InputProblem.NOT_FOUND)
        }

        source.close()

        assertThat(source.open(0).opening).isEqualTo(InputOpening.Unavailable(InputProblem.ACCESS_LOST))
        assertThat(asked).isEmpty()
    }

    /** Un descripteur que le noyau refuse de lire (un dossier) : l'entrée est indisponible, le fichier n'est pas jugé. */
    @Test
    fun anInputThatDoesNotReadIsUnavailable() {
        val directory = File(context.cacheDir, "pas-un-fichier").apply { mkdirs() }

        assertThat(outcome(Probe.DONE, opener(directory)))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.READ_FAILED)))
    }

    @Test
    fun anInputOpenedForWritingIsRefusedByTheEngine() {
        val writable = opener(document, ParcelFileDescriptor.MODE_READ_WRITE)

        assertThat(outcome(Probe.DONE, writable)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun anInputTheAppCannotOpenFailsWithItsReason() {
        val lost = InputOpener { InputOpening.Unavailable(InputProblem.ACCESS_LOST) }

        assertThat(outcome(Probe.DONE, lost))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.ACCESS_LOST)))
    }

    /** Laissée passer, l'exception serait journalisée par Binder avec son message, et le chemin qu'il porte (R-25). */
    @Test
    fun anOpenerThatThrowsLeavesTheInputUnavailable() {
        val throwing = InputOpener { throw FileNotFoundException("/storage/emulated/0/Download/secret.pdf") }

        assertThat(outcome(Probe.DONE, throwing))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.OPEN_FAILED)))
    }

    /** Chaque descripteur passé à `:pdf` est fermé ici, une fois copié dans la réponse. */
    @Test
    fun theAppKeepsNoDescriptorOfTheInputsItHandsOver() {
        val handed = CopyOnWriteArrayList<ParcelFileDescriptor>()
        val opener = InputOpener {
            InputOpening.Opened(
                ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY).also { handed += it },
            )
        }

        repeat(ROUNDS) { assertThat(outcome(Probe.DONE, opener)).isInstanceOf(Outcome.Done::class.java) }

        assertThat(handed).hasSize(ROUNDS)
        assertThat(handed.filter { it.fileDescriptor.valid() }).isEmpty()
    }

    /**
     * L'entrée est fermée dans `:pdf` dès qu'elle est copiée : pendant la modification, la sonde voit ouverte la copie,
     * jamais l'entrée. La copie perdue avant `run`, l'entrée y est rouverte, puis refermée.
     */
    @Test
    fun theEngineClosesTheInputOnceItIsCopied() {
        val input = File(context.cacheDir, "entree-${UUID.randomUUID()}.pdf").apply { writeBytes(document.readBytes()) }
        try {
            val workspace = workspaceOf(Probe.LISTS_DESCRIPTORS)
            val inputs = opener(input)
            val plan = (plan(Probe.LISTS_DESCRIPTORS.request(workspace), inputs) as Outcome.Done).value
            check(copyIn(workspace).delete()) { "copie absente" }

            assertThat(finished(events(plan.acceptingAll(), inputs))).isInstanceOf(Outcome.Done::class.java)

            val open = seenIn(workspace)
            assertThat(open.filter { it.endsWith("/${Workspace.INPUT}/${InputCopy.NAME}") }).isNotEmpty()
            assertThat(open.filter { it.endsWith(input.name) }).isEmpty()
        } finally {
            input.delete()
        }
    }

    /** Ce qu'une tâche a ouvert et pas refermé, sa fin le ferme : le filet de [RunningJob], vu dans ce processus. */
    @Test
    fun aJobClosesAtItsEndTheInputsLeftOpen() {
        val space = AndroidDiskSpace(context.getSystemService(StorageManager::class.java))
        val job = RunningJob(
            JobRequest(id = 1, Probe.DONE.request(workspaceOf(Probe.DONE)), JobStage.Check),
            InputSource(listOf(InputRef(0)), readsDocument),
            JobListener(onProgress = { _, _ -> }, onFinished = {}),
            Workspaces(Workspaces.rootIn(context), space),
            clock = System::nanoTime,
            forget = {},
        )
        val input = job.openInput(InputRef(0))
        assertThat(input.fileDescriptor.valid()).isTrue()

        job.finish(JobEnd.Cancelled)

        assertThat(input.fileDescriptor.valid()).isFalse()
    }

    /**
     * Un descripteur que l'appli a déjà lu en partie (un fournisseur qui a regardé l'en-tête) : le moteur le copie depuis
     * son début, pas depuis sa position, que les deux processus partagent.
     */
    @Test
    fun aDescriptorAlreadyReadIsCopiedFromItsStart() {
        val bytes = document.readBytes()
        val read = InputOpener {
            val descriptor = ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY)
            Os.lseek(descriptor.fileDescriptor, HEADER_BYTES, OsConstants.SEEK_SET)
            InputOpening.Opened(descriptor)
        }

        val plan = (plan(request(Probe.DONE), read) as Outcome.Done).value

        assertThat(plan.fingerprint).isEqualTo(fingerprintOf(bytes))
    }

    /**
     * Un fichier qui n'a pas la taille qu'il dit : changé pendant la copie, ou un fichier du noyau, qui se dit vide et
     * ne l'est pas. La copie n'est pas celle du fichier : l'entrée ne se lit pas.
     */
    @Test
    fun aFileWhoseSizeIsNotWhatItHoldsIsUnavailable() {
        val kernel = opener(File("/proc/self/status"))

        assertThat(outcome(Probe.DONE, kernel))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.READ_FAILED)))
    }

    /** Un fournisseur sans fichier donne un tube : il se copie comme un fichier, et `run` reprend la copie. */
    @Test
    fun aPipeIsCopiedAsAFileIs() {
        val bytes = document.readBytes()
        val (asked, pipe) = counting(
            InputOpener {
                val (read, write) = ParcelFileDescriptor.createReliablePipe()
                feed(write, bytes)
                InputOpening.Opened(read)
            },
        )
        val plan = (plan(request(Probe.DONE), pipe) as Outcome.Done).value

        assertThat(plan.fingerprint).isEqualTo(fingerprintOf(bytes))
        assertThat(finished(events(plan.acceptingAll(), pipe))).isInstanceOf(Outcome.Done::class.java)
        assertThat(asked.get()).isEqualTo(1)
    }

    /**
     * Une paire de sockets s'ouvre en lecture et en écriture par nature, et n'est pas un tube : le moteur la lit quand
     * même, en séquence, et en tire l'empreinte de ses octets.
     */
    @Test
    fun aSocketPairIsReadToo() {
        val bytes = document.readBytes()
        val socket = InputOpener {
            val (read, write) = ParcelFileDescriptor.createReliableSocketPair()
            feed(write, bytes)
            InputOpening.Opened(read)
        }

        val plan = (plan(request(Probe.DONE), socket) as Outcome.Done).value

        assertThat(plan.fingerprint).isEqualTo(fingerprintOf(bytes))
    }

    /** Un fournisseur qui dit son échec en fermant le tube : la copie, tronquée, n'est pas jugée. */
    @Test
    fun aPipeClosedWithAnErrorIsUnavailable() {
        val half = document.readBytes().let { it.copyOf(it.size / 2) }
        val failing = InputOpener {
            val (read, write) = ParcelFileDescriptor.createReliablePipe()
            feed(write, half, error = "fournisseur en échec")
            InputOpening.Opened(read)
        }

        assertThat(outcome(Probe.DONE, failing))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.READ_FAILED)))
    }

    /**
     * Un tube qui ne donne rien : la copie attend en lisant l'annulation. Annulée, la tâche finit avant la grâce, et
     * `:pdf` vit ; une lecture bloquée l'aurait fait arrêter par le chien de garde.
     */
    @Test
    fun aStalledPipeIsCancelledAndTheEngineLivesOn() {
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        try {
            val opened = CompletableDeferred<Unit>()
            val stalled = InputOpener {
                opened.complete(Unit)
                InputOpening.Opened(read)
            }
            val pid = runBlocking {
                withTimeout(TIMEOUT_MILLIS) {
                    val planning = async { jobs.check(request(Probe.DONE), stalled) }
                    opened.await()
                    delay(WAITING_MILLIS)
                    val pid = checkNotNull(pidOf(PROBE))
                    planning.cancelAndJoin()
                    pid
                }
            }

            Thread.sleep(GRACE_MILLIS + MARGIN_MILLIS)

            assertThat(pidOf(PROBE)).isEqualTo(pid)
            assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
            assertThat(pidOf(PROBE)).isEqualTo(pid)
        } finally {
            write.close()
        }
    }

    /**
     * Écrit [bytes] dans [sink] sur un fil à part, comme un fournisseur, puis le ferme, avec [error] s'il en dit une.
     * Un moteur qui cesse de lire fait échouer l'écriture : seule compte alors la fin du tube.
     */
    private fun feed(sink: ParcelFileDescriptor, bytes: ByteArray, error: String? = null) = thread {
        try {
            var written = 0
            while (written < bytes.size) written += Os.write(sink.fileDescriptor, bytes, written, bytes.size - written)
        } catch (expected: ErrnoException) {
            // Plus de lecteur.
        } catch (expected: InterruptedIOException) {
            // Idem.
        } finally {
            try {
                if (error == null) sink.close() else sink.closeWithError(error)
            } catch (expected: IOException) {
                // Le lecteur est parti avant la fin : rien à lui dire.
            }
        }
    }

    private companion object {
        const val ROUNDS = 3
        const val HEADER_BYTES = 1_024L
    }
}
