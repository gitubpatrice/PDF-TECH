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
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Refusal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File

/**
 * Le contrat minimal d'un processus à l'autre (docs/03-ARCHITECTURE.md §13, §18 étape 2) : la vraie enveloppe, la vraie
 * demande scellée, les vraies issues, la source d'entrées, l'annulation et le chien de garde, entre le processus du
 * test (l'appli) et `:probe`, qui tient le vrai binder du service avec des outils de sonde ([ProbeTools]).
 */
class FrontierTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val probe = ComponentName(context, ProbeService::class.java)
    private val jobs = EngineJobs(context, probe, Dispatchers.IO, scope, graceMillis = GRACE_MILLIS)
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

    @Test
    fun aProgressThatGoesBackIsAProgrammingError() {
        assertThat(outcome(Probe.BAD_PROGRESS)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun progressIsMonotoneAndTheOutcomeComesLast() {
        val events = events(Probe.PROGRESS)

        val progress = events.dropLast(1).map { it as JobEvent.Progress }
        assertThat(progress).isNotEmpty()
        assertThat(progress.map { it.total }.toSet()).containsExactly(ProbeTools.PAGES)
        assertThat(progress.map { it.done }).isInStrictOrder()
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    @Test
    fun theEngineReadsAnInputTheAppOpensForIt() {
        val file = File(context.cacheDir, "input.bin").apply { writeBytes(ByteArray(INPUT_BYTES) { it.toByte() }) }
        val readOnly = opener(file, ParcelFileDescriptor.MODE_READ_ONLY)

        assertThat(outcome(Probe.READ_INPUT, readOnly))
            .isEqualTo(Outcome.Done(Outputs(listOf(OutputFile("size-$INPUT_BYTES", OutputKind.PDF)))))
    }

    @Test
    fun anInputOpenedForWritingIsRefusedByTheEngine() {
        val file = File(context.cacheDir, "input.bin").apply { writeBytes(ByteArray(INPUT_BYTES)) }
        val writable = opener(file, ParcelFileDescriptor.MODE_READ_WRITE)

        assertThat(outcome(Probe.READ_INPUT, writable)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun anInputTheAppCannotOpenFailsWithItsReason() {
        val lost = InputOpener { InputOpening.Unavailable(InputProblem.ACCESS_LOST) }

        assertThat(outcome(Probe.READ_INPUT, lost))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.ACCESS_LOST)))
    }

    /** Chaque descripteur passé à `:pdf` est fermé ici : vingt entrées ouvertes, aucun descripteur de plus. */
    @Test
    fun theAppKeepsNoDescriptorOfTheInputsItHandsOver() {
        val file = File(context.cacheDir, "input.bin").apply { writeBytes(ByteArray(INPUT_BYTES)) }
        val readOnly = opener(file, ParcelFileDescriptor.MODE_READ_ONLY)
        outcome(Probe.READ_INPUT, readOnly)
        val before = openDescriptors()

        repeat(ROUNDS) { assertThat(outcome(Probe.READ_INPUT, readOnly)).isInstanceOf(Outcome.Done::class.java) }

        assertThat(openDescriptors()).isAtMost(before + DESCRIPTOR_SLACK)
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

    @Test
    fun aCancelledJobThatNeverYieldsGetsTheEngineStopped() {
        leaveOnFirstProgress(Probe.STUCK)
        val pid = checkNotNull(pidOf(PROBE))

        assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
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

    @Test
    fun anEngineOutOfMemorySaysSoThenIsStopped() {
        outcome(Probe.DONE)
        val pid = checkNotNull(pidOf(PROBE))

        assertThat(outcome(Probe.OOM)).isEqualTo(Outcome.Failed(Failure.OutOfMemory))

        assertThat(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()
        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
    }

    /** L'appli meurt pendant une tâche qui ne rend jamais la main : `:pdf`, orphelin, s'arrête seul après la grâce. */
    @Test
    fun anEngineLeftWithAStuckJobByADeadAppStopsItself() {
        val marker = OrphanService.startedMarker(context).apply { delete() }
        val orphan = Intent(context, OrphanService::class.java)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        check(context.bindService(orphan, connection, Context.BIND_AUTO_CREATE))
        try {
            assertThat(waitUntil(TIMEOUT_MILLIS) { marker.exists() }).isTrue()
            val probePid = checkNotNull(pidOf(PROBE))

            Process.killProcess(checkNotNull(pidOf(ORPHAN)))

            assertThat(waitUntil(ProbeService.GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
        } finally {
            context.unbindService(connection)
        }
    }

    private fun outcome(probe: Probe, inputs: InputOpener = noInput): Outcome<Outputs> =
        (events(probe, inputs).last() as JobEvent.Finished).outcome

    private fun events(probe: Probe, inputs: InputOpener = noInput): List<JobEvent<Outputs>> = runBlocking {
        withTimeout(TIMEOUT_MILLIS) {
            jobs.run(probe.request(), inputs).toList()
        }
    }

    /** Lance la tâche et quitte la collecte à sa première progression : la tâche tourne, et le client l'annule. */
    private fun leaveOnFirstProgress(probe: Probe) = runBlocking {
        withTimeout(TIMEOUT_MILLIS) {
            jobs.run(probe.request(), noInput).first { it is JobEvent.Progress }
        }
    }

    private fun opener(file: File, mode: Int) = InputOpener {
        InputOpening.Opened(ParcelFileDescriptor.open(file, mode))
    }

    private fun pidOf(suffix: String): Int? = context.getSystemService(ActivityManager::class.java).runningAppProcesses
        ?.firstOrNull { it.processName == context.packageName + suffix }
        ?.pid

    private fun openDescriptors(): Int = File("/proc/self/fd").list()?.size ?: 0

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
        const val MARGIN_MILLIS = 1_000L
        const val DEATH_MILLIS = 5_000L

        /** Android relance un service lié mort après une seconde, la première fois. */
        const val RESTART_MILLIS = 3_000L
        const val TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 50L
        const val INPUT_BYTES = 70_000
        const val ROUNDS = 20
        const val DESCRIPTOR_SLACK = 3
    }
}
