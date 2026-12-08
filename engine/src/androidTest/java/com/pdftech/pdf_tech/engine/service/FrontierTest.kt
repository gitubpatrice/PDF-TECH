package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Le contrat minimal d'un processus à l'autre (docs/03-ARCHITECTURE.md §13, §18 étape 2) : la vraie enveloppe, la vraie
 * demande scellée, les vraies issues, la source d'entrées, l'annulation et le chien de garde, entre le processus du
 * test (l'appli) et `:probe`, qui tient le vrai binder du service avec des outils de sonde ([ProbeTools]).
 */
class FrontierTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val probe = ComponentName(context, ProbeService::class.java)
    private val jobs = engineJobs(GRACE_MILLIS)
    private val noInput = InputOpener { InputOpening.Unavailable(InputProblem.NOT_FOUND) }

    @After
    fun tearDown() {
        jobs.close()
        scope.cancel()
    }

    @Test
    fun aValueCrossesTypedAsTheRequestAnnouncesIt() {
        assertThat(outcome(Probe.DONE)).isEqualTo(Outcome.Done(Outputs(listOf(OutputFile("out.pdf", OutputKind.PDF)))))
    }

    @Test
    fun aRefusalCrossesWithItsReasons() {
        assertThat(outcome(Probe.REFUSED)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
    }

    @Test
    fun aToolThatThrowsFailsTheJobAndTheEngineLivesOn() {
        assertThat(outcome(Probe.BUG)).isEqualTo(Outcome.Failed(Failure.Internal))
        val pid = pidOf(PROBE)

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    /**
     * Une issue trop grosse pour un appel `oneway` n'est pas perdue chez une appli vivante : la tâche finit en échec,
     * et `:pdf` vit. Perdue, la collecte attendrait toujours.
     */
    @Test
    fun anOutcomeTooLargeToCrossFailsTheJobAndTheEngineLivesOn() {
        outcome(Probe.DONE)
        val pid = pidOf(PROBE)

        assertThat(outcome(Probe.HUGE)).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    @Test
    fun aProgressThatGoesBackIsAProgrammingError() {
        assertThat(outcome(Probe.BAD_PROGRESS)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun progressIsMonotoneAndTheOutcomeComesLast() {
        val events = events(Probe.PROGRESS.request())

        val progress = events.dropLast(1).map { it as JobEvent.Progress }
        assertThat(progress).isNotEmpty()
        assertThat(progress.map { it.total }.toSet()).containsExactly(ProbeTools.PAGES)
        assertThat(progress.map { it.done }).isInStrictOrder()
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    /** Une collecte qui traîne perd des progressions, jamais la dernière, ni l'issue qui la suit. */
    @Test
    fun aSlowCollectorStillSeesTheLastProgressThenTheOutcome() {
        val events = runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                jobs.run(Probe.PROGRESS.request(), noInput).onEach { delay(SLOW_COLLECTOR_MILLIS) }.toList()
            }
        }

        assertThat(events.dropLast(1).last()).isEqualTo(JobEvent.Progress(ProbeTools.PAGES, ProbeTools.PAGES))
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    @Test
    fun theEngineReadsAnInputTheAppOpensForIt() {
        val readOnly = opener(inputFile(), ParcelFileDescriptor.MODE_READ_ONLY)

        assertThat(outcome(Probe.READ_INPUT, readOnly)).isEqualTo(SIZE_OF_INPUT)
    }

    /** L'entrée d'une demande est une place dans la liste de l'appli : la première de la demande peut être la seconde. */
    @Test
    fun theAppOpensTheInputTheRequestNames() {
        val file = inputFile()
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        }

        assertThat(outcome(Probe.READ_INPUT.request(InputRef(1)), opener)).isEqualTo(SIZE_OF_INPUT)
        assertThat(asked).containsExactly(InputRef(1))
    }

    @Test
    fun theAppOpensNoInputTheRequestDoesNotName() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Unavailable(InputProblem.NOT_FOUND)
        }

        assertThat(outcome(Probe.READ_UNDECLARED, opener)).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(asked).isEmpty()
    }

    @Test
    fun anInputOpenedForWritingIsRefusedByTheEngine() {
        val writable = opener(inputFile(), ParcelFileDescriptor.MODE_READ_WRITE)

        assertThat(outcome(Probe.READ_INPUT, writable)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun anInputTheAppCannotOpenFailsWithItsReason() {
        val lost = InputOpener { InputOpening.Unavailable(InputProblem.ACCESS_LOST) }

        assertThat(outcome(Probe.READ_INPUT, lost))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.ACCESS_LOST)))
    }

    /** Laissée passer, l'exception serait journalisée par Binder avec son message, et le chemin qu'il porte (R-25). */
    @Test
    fun anOpenerThatThrowsLeavesTheInputUnavailable() {
        val throwing = InputOpener { throw FileNotFoundException("/storage/emulated/0/Download/secret.pdf") }

        assertThat(outcome(Probe.READ_INPUT, throwing))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.OPEN_FAILED)))
    }

    /** Chaque descripteur passé à `:pdf` est fermé ici, une fois copié dans la réponse. */
    @Test
    fun theAppKeepsNoDescriptorOfTheInputsItHandsOver() {
        val file = inputFile()
        val handed = CopyOnWriteArrayList<ParcelFileDescriptor>()
        val opener = InputOpener {
            InputOpening.Opened(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { handed += it })
        }

        repeat(ROUNDS) { assertThat(outcome(Probe.READ_INPUT, opener)).isEqualTo(SIZE_OF_INPUT) }

        assertThat(handed).hasSize(ROUNDS)
        assertThat(handed.filter { it.fileDescriptor.valid() }).isEmpty()
    }

    /** L'entrée est le bout de lecture d'un tube : fermé dans `:pdf`, il n'a plus de lecteur, et l'écriture échoue. */
    @Test
    fun theEngineClosesTheInputsAToolLeavesOpen() {
        val (read, write) = ParcelFileDescriptor.createPipe()
        ParcelFileDescriptor.AutoCloseOutputStream(write).use { sink ->
            assertThat(outcome(Probe.LEAK_INPUT, InputOpener { InputOpening.Opened(read) }))
                .isInstanceOf(Outcome.Done::class.java)

            assertThrows(IOException::class.java) { sink.write(1) }
        }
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

    /** Une fin, que `:pdf` l'envoie ou que le client la constate (`:pdf` arrêté), est la dernière chose qui passe. */
    @Test
    fun aFinishedListenerPassesNothingMore() {
        val heard = CopyOnWriteArrayList<Any>()
        val listener = JobListener(onProgress = { done, _ -> heard += done }, onFinished = { heard += it })

        listener.progress(1, 2)
        listener.end(JobEnd.Failed(Failure.EngineStopped))
        listener.progress(2, 2)
        listener.finished(JobResult(JobEnd.Cancelled))

        assertThat(heard).containsExactly(1, JobEnd.Failed(Failure.EngineStopped)).inOrder()
    }

    @Test
    fun aCancelledJobThatReachesACheckpointStopsAndTheEngineLivesOn() {
        leaveOnFirstProgress(Probe.PATIENT)
        val pid = pidOf(PROBE)

        Thread.sleep(GRACE_MILLIS + MARGIN_MILLIS)

        assertThat(pidOf(PROBE)).isEqualTo(pid)
        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    /** Annulée en file, elle finit aussitôt : le chien de garde n'arrête pas `:pdf`, ni la tâche saine qu'il exécute. */
    @Test
    fun aJobCancelledWhileItWaitsEndsAtOnceAndSparesTheOneRunning() {
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                val slow = runningInBackground(Probe.SLOW, jobs)
                val pid = pidOf(PROBE)

                assertThat(withTimeoutOrNull(WAITING_MILLIS) { jobs.run(Probe.DONE.request(), noInput).toList() })
                    .isNull()

                assertThat((slow.await().last() as JobEvent.Finished).outcome).isInstanceOf(Outcome.Done::class.java)
                assertThat(pidOf(PROBE)).isEqualTo(pid)
            }
        }
    }

    @Test
    fun aCancelledJobThatNeverYieldsGetsTheEngineStopped() {
        leaveOnFirstProgress(Probe.STUCK)
        val pid = checkNotNull(pidOf(PROBE))

        assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
    }

    /** Un délai de grâce qui n'expire pas pendant le test : seul le tas épuisé peut y faire arrêter `:pdf`. */
    @Test
    fun aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped() {
        engineJobs(NEVER_MILLIS).use { patient ->
            outcome(Probe.DONE, on = patient)
            val pid = checkNotNull(pidOf(PROBE))

            leaveOnFirstProgress(Probe.OOM_WHEN_CANCELLED, on = patient)

            assertThat(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()
        }
    }

    @Test
    fun anEngineThatDiesFailsTheJobAndTheNextOneStartsAfresh() {
        assertThat(outcome(Probe.DIE)).isEqualTo(Outcome.Failed(Failure.EngineStopped))

        // Le lien s'est défait à la mort de `:pdf` : Android ne le relance pas pour lui. Relancé, il rouvrirait le même
        // fichier, et planterait encore (PdfConnection de Read Files Tech).
        Thread.sleep(RESTART_MILLIS)
        assertThat(pidOf(PROBE)).isNull()

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
    }

    /** Lancée aussitôt après un plantage de `:pdf`, la tâche suivante part dans un neuf, quand le système l'a vu mort. */
    @Test
    fun aJobLaunchedRightAfterACrashRunsInAFreshEngine() {
        repeat(CRASH_ROUNDS) {
            assertThat(outcome(Probe.DIE)).isEqualTo(Outcome.Failed(Failure.EngineStopped))
            assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        }
    }

    /**
     * Avant un lien neuf, le client attend que le système ait oublié le `:pdf` arrêté, pas seulement que sa mort soit
     * vue ici : le système donnerait sinon au lien neuf le binder du processus mourant.
     */
    @Test
    fun aLinkWhoseEngineIsStoppedWaitsUntilTheSystemForgetsIt() {
        val link = EngineConnection(context, probe)
        try {
            runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            val pid = checkNotNull(pidOf(PROBE))

            link.kill()
            runBlocking { link.awaitGone() }

            assertThat(pidOf(PROBE)).isNotEqualTo(pid)
            assertThat(link.stopped).isTrue()
        } finally {
            link.close()
        }
    }

    /** La tâche suivante, lancée aussitôt l'issue reçue, attend que l'ancien `:pdf` soit oublié, et part dans un neuf. */
    @Test
    fun anEngineOutOfMemorySaysSoAndTheNextJobRunsInAFreshOne() {
        outcome(Probe.DONE)
        val pid = checkNotNull(pidOf(PROBE))

        assertThat(outcome(Probe.OOM)).isEqualTo(Outcome.Failed(Failure.OutOfMemory))

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isNotEqualTo(pid)
    }

    /**
     * Délié pendant une tâche, le service est détruit, et la liaison suivante en crée un neuf, avec son binder, dans le
     * même `:pdf`. Sa tâche attend la voie unique : deux voies, et la sonde la ferait échouer.
     */
    @Test
    fun aBinderBornOfARebindingSharesTheOneToolLane() {
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                val binders = bindersIn(jobs)
                val slow = runningInBackground(Probe.SLOW, jobs)

                jobs.close()
                engineJobs(GRACE_MILLIS).use { next ->
                    assertThat(bindersIn(next)).isEqualTo(binders + 1)
                }

                assertThat((slow.await().last() as JobEvent.Finished).outcome).isInstanceOf(Outcome.Done::class.java)
            }
        }
    }

    /** L'appli meurt pendant une tâche qui ne rend jamais la main : `:pdf`, orphelin, s'arrête seul après la grâce. */
    @Test
    fun anEngineLeftWithAStuckJobByADeadAppStopsItself() {
        orphanOf(Probe.STUCK) { probePid ->
            assertThat(waitUntil(ProbeService.GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
        }
    }

    /**
     * L'appli meurt pendant une tâche qui lit l'annulation : elle s'arrête, et `:pdf` vit. Une tâche qui tournerait
     * encore tiendrait la voie : la suivante ne finirait pas.
     */
    @Test
    fun anEngineLeftWithACooperativeJobByADeadAppLivesOn() {
        orphanOf(Probe.PATIENT) { probePid ->
            Thread.sleep(ProbeService.GRACE_MILLIS + MARGIN_MILLIS)

            assertThat(pidOf(PROBE)).isEqualTo(probePid)
            assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        }
    }

    @Test
    fun aJobLaunchedAfterCloseIsAProgrammingError() {
        jobs.close()

        assertThrows(IllegalStateException::class.java) { outcome(Probe.DONE) }
    }

    private fun engineJobs(graceMillis: Long) = EngineJobs(context, probe, Dispatchers.IO, scope, graceMillis)

    private fun outcome(probe: Probe, inputs: InputOpener = noInput, on: EngineJobs = jobs): Outcome<Outputs> =
        outcome(probe.request(), inputs, on)

    private fun outcome(request: RotatePages, inputs: InputOpener = noInput, on: EngineJobs = jobs): Outcome<Outputs> =
        (events(request, inputs, on).last() as JobEvent.Finished).outcome

    private fun events(request: RotatePages, inputs: InputOpener = noInput, on: EngineJobs = jobs) = runBlocking {
        withTimeout(TIMEOUT_MILLIS) {
            on.run(request, inputs).toList()
        }
    }

    /** Lance la tâche et quitte la collecte à sa première progression : la tâche tourne, et le client l'annule. */
    private fun leaveOnFirstProgress(probe: Probe, on: EngineJobs = jobs) {
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                on.run(probe.request(), noInput).first { it is JobEvent.Progress }
            }
        }
    }

    /** Lance la tâche dans [CoroutineScope], et rend la main quand elle tourne dans `:probe`. */
    private suspend fun CoroutineScope.runningInBackground(probe: Probe, on: EngineJobs): Deferred<List<JobEvent<Outputs>>> {
        val running = CompletableDeferred<Unit>()
        val collected = async(Dispatchers.IO) {
            on.run(probe.request(), noInput).onEach { if (it is JobEvent.Progress) running.complete(Unit) }.toList()
        }
        running.await()
        return collected
    }

    /** Le nombre de binders du service créés dans `:probe`, que la tâche attende la voie ou non. */
    private fun bindersIn(on: EngineJobs): Int {
        val done = outcome(Probe.BINDERS, on = on) as Outcome.Done
        return done.value.files.single().name.removePrefix("binders-").toInt()
    }

    /**
     * Un second client, dans `:orphan`, lance [probe] dans `:probe` ; une fois la tâche en cours, il est tué, et
     * [afterItsDeath] reçoit le pid de `:probe`.
     */
    private fun orphanOf(probe: Probe, afterItsDeath: (probePid: Int) -> Unit) {
        val marker = OrphanService.startedMarker(context).apply { delete() }
        val orphan = Intent(context, OrphanService::class.java).putExtra(OrphanService.PROBE, probe.name)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        check(context.bindService(orphan, connection, Context.BIND_AUTO_CREATE))
        try {
            assertThat(waitUntil(TIMEOUT_MILLIS) { marker.exists() }).isTrue()
            val probePid = checkNotNull(pidOf(PROBE))

            Process.killProcess(checkNotNull(pidOf(ORPHAN)))

            afterItsDeath(probePid)
        } finally {
            context.unbindService(connection)
        }
    }

    private fun inputFile() = File(context.cacheDir, "input.bin").apply {
        writeBytes(ByteArray(INPUT_BYTES) { it.toByte() })
    }

    private fun opener(file: File, mode: Int) = InputOpener {
        InputOpening.Opened(ParcelFileDescriptor.open(file, mode))
    }

    private fun pidOf(suffix: String): Int? = context.getSystemService(ActivityManager::class.java).runningAppProcesses
        ?.firstOrNull { it.processName == context.packageName + suffix }
        ?.pid

    private fun waitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val until = System.nanoTime() + timeoutMillis * 1_000_000
        while (System.nanoTime() < until) {
            if (condition()) return true
            Thread.sleep(POLL_MILLIS)
        }
        return condition()
    }

    private companion object {
        const val PROBE = ":probe"
        const val ORPHAN = ":orphan"
        const val GRACE_MILLIS = 1_000L
        const val NEVER_MILLIS = 600_000L
        const val MARGIN_MILLIS = 1_000L
        const val DEATH_MILLIS = 5_000L
        const val WAITING_MILLIS = 300L
        const val SLOW_COLLECTOR_MILLIS = 1_000L

        /** Android relance un service lié mort après une seconde, la première fois. */
        const val RESTART_MILLIS = 3_000L
        const val TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 50L
        const val INPUT_BYTES = 70_000
        const val ROUNDS = 3
        const val CRASH_ROUNDS = 3
        val SIZE_OF_INPUT = Outcome.Done(Outputs(listOf(OutputFile("size-$INPUT_BYTES", OutputKind.PDF))))
    }
}
