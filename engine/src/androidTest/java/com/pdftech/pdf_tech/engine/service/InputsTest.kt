package com.pdftech.pdf_tech.engine.service

import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.write.Workspace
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Les entrées de l'appli et leur copie (docs/03-ARCHITECTURE.md §3 et §6, D-057) : la source n'ouvre que ce que la
 * demande nomme, une fois par plan ; l'appli ne garde aucun descripteur ; le moteur ne fait que lire une entrée, même
 * rendue en écriture, copie un fichier comme un tube ou une paire de sockets, la referme dès la copie faite, et lit
 * l'annulation pendant qu'un tube ne donne rien ([FrontierHarness]).
 */
internal class InputsTest : FrontierHarness() {

    /**
     * L'entrée d'une demande est une place dans la liste de l'appli : la première de la demande peut être la seconde.
     * Elle est ouverte une fois par plan : `run` reprend la copie de `check`.
     */
    @Test
    fun theAppOpensTheInputTheRequestNamesOncePerPlan() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input, _ ->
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
        val source = InputSource(listOf(InputRef(0))) { input, _ ->
            asked += input
            InputOpening.Unavailable(InputProblem.NOT_FOUND)
        }

        assertThrows(IllegalArgumentException::class.java) { source.open(1) }
        assertThat(asked).isEmpty()
    }

    @Test
    fun aClosedInputSourceOpensNothingMore() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val source = InputSource(listOf(InputRef(0))) { input, _ ->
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

    /**
     * Un fournisseur peut rendre un fichier en lecture et écriture pour le mode « r » : le moteur ne fait que le copier,
     * et le fichier sort de la tâche tel qu'il y est entré (D-061, E4, T5).
     */
    @Test
    fun anInputOpenedForWritingIsOnlyRead() {
        val bytes = document.readBytes()
        val input = File(context.cacheDir, "entree-${UUID.randomUUID()}.pdf").apply { writeBytes(bytes) }
        try {
            val writable = opener(input, ParcelFileDescriptor.MODE_READ_WRITE)
            val plan = (plan(request(Probe.DONE), writable) as Outcome.Done).value

            assertThat(plan.fingerprint).isEqualTo(fingerprintOf(bytes))
            assertThat(finished(events(plan.acceptingAll(), writable))).isInstanceOf(Outcome.Done::class.java)
            assertThat(input.readBytes()).isEqualTo(bytes)
        } finally {
            input.delete()
        }
    }

    @Test
    fun anInputTheAppCannotOpenFailsWithItsReason() {
        val lost = InputOpener { _, _ -> InputOpening.Unavailable(InputProblem.ACCESS_LOST) }

        assertThat(outcome(Probe.DONE, lost))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.ACCESS_LOST)))
    }

    /** Laissée passer, l'exception serait journalisée par Binder avec son message, et le chemin qu'il porte (R-25). */
    @Test
    fun anOpenerThatThrowsLeavesTheInputUnavailable() {
        val throwing = InputOpener { _, _ -> throw FileNotFoundException("/storage/emulated/0/Download/secret.pdf") }

        assertThat(outcome(Probe.DONE, throwing))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.OPEN_FAILED)))
    }

    /** Chaque descripteur passé à `:pdf` est fermé ici, une fois copié dans la réponse. */
    @Test
    fun theAppKeepsNoDescriptorOfTheInputsItHandsOver() {
        val handed = CopyOnWriteArrayList<ParcelFileDescriptor>()
        val opener = InputOpener { _, _ ->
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
        val job = jobInThisProcess(JobListener(onProgress = { _, _ -> }, onFinished = {}))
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
        val read = InputOpener { _, _ ->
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
        val (asked, pipe) = counting(pipeOf(bytes))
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
        val socket = InputOpener { _, _ ->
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
        val failing = InputOpener { _, _ ->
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
            val stalled = InputOpener { _, _ ->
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
     * Une ouverture qui attend un fournisseur en ligne (un fichier qui se télécharge) : la collecte annulée annule son
     * signal, l'ouvreur rend la main comme `ContentResolver.openFileDescriptor`, et la tâche finit avant la grâce ;
     * `:pdf` vit. Sans le signal, le fil du Binder resterait pris, et le chien de garde arrêterait `:pdf` (D-061, E4,
     * T2a).
     */
    @Test
    fun anOpeningThatWaitsIsCancelledWithItsJob() {
        val waiting = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val online = InputOpener { _, cancellation ->
            val cancelled = CountDownLatch(1)
            cancellation.setOnCancelListener { cancelled.countDown() }
            waiting.complete(Unit)
            check(cancelled.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) { "signal jamais annulé" }
            released.complete(Unit)
            throw OperationCanceledException()
        }
        val pid = runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                val planning = async { jobs.check(request(Probe.DONE), online) }
                waiting.await()
                val pid = checkNotNull(pidOf(PROBE))
                planning.cancelAndJoin()
                released.await()
                pid
            }
        }

        Thread.sleep(GRACE_MILLIS + MARGIN_MILLIS)

        assertThat(pidOf(PROBE)).isEqualTo(pid)
        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    private companion object {
        const val ROUNDS = 3
        const val HEADER_BYTES = 1_024L
    }
}
