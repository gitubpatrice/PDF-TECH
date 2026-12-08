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
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Le contrat d'un processus à l'autre (docs/03-ARCHITECTURE.md §5, §13, §18 étapes 2 et 2.3) : la vraie enveloppe et
 * son étape, la vraie demande scellée, les vraies issues, la source d'entrées, l'annulation et le chien de garde, entre
 * le processus du test (l'appli) et `:probe`, qui tient le vrai binder du service. Chaque tâche fait son plan (`check`)
 * puis l'exécute (`run`) sur un PDF du corpus, ouvert et jugé par la vraie tâche sur un document ; la sonde
 * ([ProbeTools]) tient la place de l'outil.
 */
class FrontierTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val probe = ComponentName(context, ProbeService::class.java)
    private val jobs = engineJobs(GRACE_MILLIS)
    private val workspaces = CopyOnWriteArrayList<WorkspaceRef>()

    /** Le document des demandes : sain, ni signé ni chiffré ; Pivoter le réécrit sans rien à accepter. */
    private val document = Corpus.file(PLAIN)
    private val readsDocument = opener(document)

    /** Ce que rend [Probe.READ_INPUT] quand elle lit [document]. */
    private val sizeOfDocument = Outcome.Done(Outputs(listOf(OutputFile("size-${document.length()}", OutputKind.PDF))))

    /** L'appli supprime les espaces de travail de ses demandes (R-21). */
    @After
    fun tearDown() {
        jobs.close()
        scope.cancel()
        workspaces.forEach { directoryOf(it).deleteRecursively() }
    }

    @Test
    fun aValueCrossesTypedAsTheRequestAnnouncesIt() {
        assertThat(outcome(Probe.DONE)).isEqualTo(Outcome.Done(Outputs(listOf(OutputFile("out.pdf", OutputKind.PDF)))))
    }

    @Test
    fun aRefusalCrossesWithItsReasons() {
        assertThat(outcome(Probe.REFUSED)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
    }

    /** `check` rend les termes, et n'écrit rien : la sonde n'a pas tourné, et `scratch/` est vide. */
    @Test
    fun aPlanCrossesWithItsTermsAndWritesNothing() {
        val workspace = workspaceOf(Probe.DONE)

        val plan = plan(Probe.DONE.request(workspace), opener(Corpus.file(APPEND_ONLY)))

        assertThat((plan as Outcome.Done).value.terms).isEqualTo(PlanTerms(consequences = setOf(Consequence.HistoryKept)))
        assertThat(contentsOf(workspace)).containsExactly(ProbeTools.BEHAVIOUR, Workspace.SCRATCH)
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /** Une conséquence que l'utilisateur n'a pas acceptée refuse l'exécution : l'outil ne tourne pas. */
    @Test
    fun aConsequenceNotAcceptedRefusesTheRunAndTheToolNeverRuns() {
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(Corpus.file(APPEND_ONLY))
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value

        assertThat(finished(events(plan.accept(emptySet()), inputs)))
            .isEqualTo(Outcome.Refused(listOf(Refusal.NeedsConsent(setOf(Consequence.HistoryKept)))))
        assertThat(ranIn(workspace)).isFalse()

        assertThat(finished(events(plan.accept(setOf(Consequence.HistoryKept)), inputs)))
            .isInstanceOf(Outcome.Done::class.java)
        assertThat(ranIn(workspace)).isTrue()
    }

    /**
     * Le fichier a changé entre le plan et l'exécution : `run` le rejuge sur le fichier tel qu'il est alors. Refusé, il
     * dit ses motifs ; jugé autrement, le plan a changé, avant tout accord manquant (un avis de plus, ou une
     * conséquence de plus) ; et l'outil ne tourne pas.
     */
    @Test
    fun aDocumentThatChangedSinceItsPlanIsJudgedAgainAndTheToolNeverRuns() {
        val file = File(context.cacheDir, "changeant.pdf").apply { writeBytes(document.readBytes()) }
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(file)
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        assertThat(plan.terms).isEqualTo(PlanTerms())
        val changes = mapOf(
            CERTIFIED to Outcome.Refused(listOf(Refusal.Certified(AllowedChanges.NONE))),
            SIGNED to Outcome.Refused(listOf(Refusal.PlanChanged)),
            APPEND_ONLY to Outcome.Refused(listOf(Refusal.PlanChanged)),
        )

        for ((changed, refused) in changes) {
            file.writeBytes(Corpus.file(changed).readBytes())

            assertThat(finished(events(plan.accept(emptySet()), inputs))).isEqualTo(refused)
        }
        assertThat(ranIn(workspace)).isFalse()
    }

    /** Une conséquence disparue change aussi le plan : l'utilisateur voit exactement ce qui sera fait. */
    @Test
    fun aConsequenceThatDisappearedChangesThePlanToo() {
        val file = File(context.cacheDir, "changeant.pdf").apply { writeBytes(Corpus.file(APPEND_ONLY).readBytes()) }
        val workspace = workspaceOf(Probe.DONE)
        val inputs = opener(file)
        val plan = (plan(Probe.DONE.request(workspace), inputs) as Outcome.Done).value
        assertThat(plan.terms).isEqualTo(PlanTerms(consequences = setOf(Consequence.HistoryKept)))

        file.writeBytes(document.readBytes())

        assertThat(finished(events(plan.acceptingAll(), inputs)))
            .isEqualTo(Outcome.Refused(listOf(Refusal.PlanChanged)))
        assertThat(ranIn(workspace)).isFalse()
    }

    /** L'accord peut dépasser les termes : ce qu'il porte de plus, la porte le lit (§5). */
    @Test
    fun aConsentLargerThanTheTermsIsEnough() {
        val plan = (plan(request(Probe.DONE)) as Outcome.Done).value
        assertThat(plan.terms).isEqualTo(PlanTerms())

        assertThat(finished(events(plan.accept(setOf(Consequence.SignatureLost)))))
            .isInstanceOf(Outcome.Done::class.java)
    }

    /** L'outil reçoit le mode que la garde a choisi, sans le redécider (D-049). */
    @Test
    fun theToolGetsTheModeTheGuardChose() {
        val modes = mapOf(PLAIN to SaveMode.FULL, APPEND_ONLY to SaveMode.INCREMENTAL)

        for ((file, mode) in modes) {
            val workspace = workspaceOf(Probe.DONE)

            assertThat(outcome(Probe.DONE.request(workspace), opener(Corpus.file(file))))
                .isInstanceOf(Outcome.Done::class.java)
            assertThat(modeIn(workspace)).isEqualTo(mode.name)
        }
    }

    @Test
    fun aDocumentTheGuardRefusesGetsNoPlan() {
        assertThat(outcome(request(Probe.DONE), opener(Corpus.file(CERTIFIED))))
            .isEqualTo(Outcome.Refused(listOf(Refusal.Certified(AllowedChanges.NONE))))
    }

    /** Sans mot de passe, le document le réclame ; avec celui de l'utilisateur, il s'ouvre, et ses droits sont jugés. */
    @Test
    fun thePasswordCrossesWithTheRequest() {
        val inputs = opener(Corpus.file(ENCRYPTED))
        val user = Password(checkNotNull(Corpus.facts.getValue(ENCRYPTED).encryption?.user))

        assertThat(outcome(request(Probe.DONE), inputs)).isEqualTo(Outcome.Refused(listOf(Refusal.PasswordRequired)))
        assertThat(outcome(request(Probe.DONE, password = user), inputs))
            .isEqualTo(Outcome.Refused(listOf(Refusal.RightDenied(DocumentRight.MODIFY_ASSEMBLY))))
    }

    /**
     * Ce que l'outil laisse dans `scratch/` (la sonde y laisse toujours un fichier) est retiré à la fin de l'étape,
     * quelle qu'en soit l'issue : une valeur, un refus, une exception, une annulation.
     */
    @Test
    fun eachStageEmptiesTheScratchOfItsWorkspaceWhateverItsEnd() {
        val ends = mapOf(
            Probe.DONE to Outcome.Done::class.java,
            Probe.REFUSED to Outcome.Refused::class.java,
            Probe.BUG to Outcome.Failed::class.java,
        )
        for ((probe, end) in ends) {
            val workspace = workspaceOf(probe)

            assertThat(outcome(probe.request(workspace))).isInstanceOf(end)

            assertThat(ranIn(workspace)).isTrue()
            assertThat(scratchOf(workspace)).isEmpty()
        }

        val cancelled = workspaceOf(Probe.PATIENT)
        leaveOnFirstProgress(Probe.PATIENT, workspace = cancelled)

        assertThat(waitUntil(TIMEOUT_MILLIS) { scratchOf(cancelled).isEmpty() }).isTrue()
    }

    /**
     * Le document ouvert déborde dans le `scratch/` de sa demande, que la fin de l'étape vide (la sonde le regarde
     * pendant que le document est ouvert ; PdfBox n'a pas de mémoire dans `:probe`).
     */
    @Test
    fun anOpenDocumentSpillsIntoTheScratchOfItsRequest() {
        val workspace = workspaceOf(Probe.LOOKS_IN_SCRATCH)

        val spilled = outcome(Probe.LOOKS_IN_SCRATCH.request(workspace)) as Outcome.Done

        assertThat(spilled.value.files.map { it.name }).hasSize(1)
        assertThat(spilled.value.files.single().name).matches("PDFBox.*\\.tmp")
        assertThat(scratchOf(workspace)).isEmpty()
    }

    /** L'espace d'abord : sans lui, l'appli n'ouvre aucune entrée, et le moteur ne le crée pas. */
    @Test
    fun aRequestWhoseWorkspaceTheAppDidNotCreateIsAProgrammingError() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }
        // Un nom neuf : un espace qu'un moteur fautif aurait créé avant ne fait ni passer ni échouer ce test ; s'il le
        // crée, tearDown le retire.
        val absent = WorkspaceRef("absent-${UUID.randomUUID()}").also { workspaces += it }

        assertThat(outcome(Probe.DONE.request(absent), opener)).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(asked).isEmpty()
        assertThat(directoryOf(absent).exists()).isFalse()
    }

    /** Un descripteur que le noyau refuse de lire (un dossier) : l'entrée est indisponible, le fichier n'est pas jugé. */
    @Test
    fun anInputThatDoesNotReadIsUnavailable() {
        val directory = File(context.cacheDir, "pas-un-fichier").apply { mkdirs() }

        assertThat(outcome(Probe.DONE, opener(directory)))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.READ_FAILED)))
    }

    @Test
    fun anAcceptedPlanRunsOnce() {
        val plan = accepted(request(Probe.DONE))

        assertThat(finished(events(plan))).isInstanceOf(Outcome.Done::class.java)

        assertThrows(IllegalStateException::class.java) { events(plan) }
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
        val events = events(accepted(request(Probe.PROGRESS)))

        val progress = events.dropLast(1).map { it as JobEvent.Progress }
        assertThat(progress).isNotEmpty()
        assertThat(progress.map { it.total }.toSet()).containsExactly(ProbeTools.PAGES)
        assertThat(progress.map { it.done }).isInStrictOrder()
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    /** Une collecte qui traîne perd des progressions, jamais la dernière, ni l'issue qui la suit. */
    @Test
    fun aSlowCollectorStillSeesTheLastProgressThenTheOutcome() {
        val plan = accepted(request(Probe.PROGRESS))
        val events = runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                jobs.run(plan, readsDocument).onEach { delay(SLOW_COLLECTOR_MILLIS) }.toList()
            }
        }

        assertThat(events.dropLast(1).last()).isEqualTo(JobEvent.Progress(ProbeTools.PAGES, ProbeTools.PAGES))
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    @Test
    fun theEngineReadsAnInputTheAppOpensForIt() {
        assertThat(outcome(Probe.READ_INPUT)).isEqualTo(sizeOfDocument)
    }

    /** L'entrée d'une demande est une place dans la liste de l'appli : la première de la demande peut être la seconde. */
    @Test
    fun theAppOpensTheInputTheRequestNames() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }

        assertThat(outcome(request(Probe.READ_INPUT, InputRef(1)), opener)).isEqualTo(sizeOfDocument)
        assertThat(asked.toSet()).containsExactly(InputRef(1))
    }

    @Test
    fun theAppOpensNoInputTheRequestDoesNotName() {
        val asked = CopyOnWriteArrayList<InputRef>()
        val opener = InputOpener { input ->
            asked += input
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }

        assertThat(outcome(Probe.READ_UNDECLARED, opener)).isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(asked.toSet()).containsExactly(InputRef(0))
    }

    @Test
    fun anInputOpenedForWritingIsRefusedByTheEngine() {
        val writable = opener(document, ParcelFileDescriptor.MODE_READ_WRITE)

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
        val handed = CopyOnWriteArrayList<ParcelFileDescriptor>()
        val opener = InputOpener {
            InputOpening.Opened(
                ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY).also { handed += it },
            )
        }

        repeat(ROUNDS) { assertThat(outcome(Probe.READ_INPUT, opener)).isEqualTo(sizeOfDocument) }

        assertThat(handed).hasSize(ROUNDS * OPENINGS_PER_ROUND)
        assertThat(handed.filter { it.fileDescriptor.valid() }).isEmpty()
    }

    /**
     * L'entrée que la sonde ouvre, la troisième (après celles du plan et de l'exécution), est le bout de lecture d'un
     * tube : fermé dans `:pdf`, il n'a plus de lecteur, et l'écriture échoue.
     */
    @Test
    fun theEngineClosesTheInputsAToolLeavesOpen() {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val openings = AtomicInteger()
        val opener = InputOpener {
            if (openings.incrementAndGet() == OPENINGS_PER_ROUND) {
                InputOpening.Opened(read)
            } else {
                InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
            }
        }
        ParcelFileDescriptor.AutoCloseOutputStream(write).use { sink ->
            assertThat(outcome(Probe.LEAK_INPUT, opener)).isInstanceOf(Outcome.Done::class.java)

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

    /**
     * Annulé en file, un plan finit aussitôt : le chien de garde n'arrête pas `:pdf`, ni la tâche saine qu'il
     * exécute.
     */
    @Test
    fun aJobCancelledWhileItWaitsEndsAtOnceAndSparesTheOneRunning() {
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                val slow = runningInBackground(Probe.SLOW, jobs)
                val pid = pidOf(PROBE)

                assertThat(withTimeoutOrNull(WAITING_MILLIS) { jobs.check(request(Probe.DONE), readsDocument) })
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

    /** Un espace de travail neuf pour [probe], que [tearDown] supprime. */
    private fun workspaceOf(probe: Probe): WorkspaceRef = probe.workspaceIn(context).also { workspaces += it }

    private fun request(probe: Probe, input: InputRef = InputRef(0), password: Password? = null): RotatePages =
        probe.request(workspaceOf(probe), input, password)

    private fun outcome(probe: Probe, inputs: InputOpener = readsDocument, on: EngineJobs = jobs): Outcome<Outputs> =
        outcome(request(probe), inputs, on)

    /** Le plan de [request], puis, s'il tient, son exécution, ses conséquences acceptées : l'issue de la dernière étape. */
    private fun outcome(request: RotatePages, inputs: InputOpener = readsDocument, on: EngineJobs = jobs): Outcome<Outputs> =
        when (val plan = plan(request, inputs, on)) {
            is Outcome.Done -> finished(events(plan.value.acceptingAll(), inputs, on))
            is Outcome.Refused -> plan
            is Outcome.Failed -> plan
        }

    private fun plan(request: RotatePages, inputs: InputOpener = readsDocument, on: EngineJobs = jobs) = runBlocking {
        withTimeout(TIMEOUT_MILLIS) { on.check(request, inputs) }
    }

    /** Le plan de [request], qui doit tenir, ses conséquences acceptées. */
    private fun accepted(request: RotatePages, on: EngineJobs = jobs): AcceptedPlan<Outputs> =
        (plan(request, readsDocument, on) as Outcome.Done).value.acceptingAll()

    private fun events(plan: AcceptedPlan<Outputs>, inputs: InputOpener = readsDocument, on: EngineJobs = jobs) =
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) { on.run(plan, inputs).toList() }
        }

    private fun finished(events: List<JobEvent<Outputs>>): Outcome<Outputs> = (events.last() as JobEvent.Finished).outcome

    private fun Plan<Outputs>.acceptingAll(): AcceptedPlan<Outputs> = accept(terms.consequences)

    /** Lance la tâche et quitte la collecte à sa première progression : la tâche tourne, et le client l'annule. */
    private fun leaveOnFirstProgress(
        probe: Probe,
        on: EngineJobs = jobs,
        workspace: WorkspaceRef = workspaceOf(probe),
    ) {
        val plan = accepted(probe.request(workspace), on)
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                on.run(plan, readsDocument).first { it is JobEvent.Progress }
            }
        }
    }

    /** Fait le plan de la tâche, l'exécute dans [CoroutineScope], et rend la main quand elle tourne dans `:probe`. */
    private suspend fun CoroutineScope.runningInBackground(probe: Probe, on: EngineJobs): Deferred<List<JobEvent<Outputs>>> {
        val plan = (on.check(request(probe), readsDocument) as Outcome.Done).value.acceptingAll()
        val running = CompletableDeferred<Unit>()
        val collected = async(Dispatchers.IO) {
            on.run(plan, readsDocument).onEach { if (it is JobEvent.Progress) running.complete(Unit) }.toList()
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
        val orphan = Intent(context, OrphanService::class.java)
            .putExtra(OrphanService.PROBE, probe.name)
            .putExtra(OrphanService.WORKSPACE, workspaceOf(probe).name)
            .putExtra(OrphanService.INPUT, document.absolutePath)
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

    private fun opener(file: File, mode: Int = ParcelFileDescriptor.MODE_READ_ONLY) = InputOpener {
        InputOpening.Opened(ParcelFileDescriptor.open(file, mode))
    }

    private fun directoryOf(workspace: WorkspaceRef) = File(Workspaces.rootIn(context.cacheDir), workspace.name)

    private fun contentsOf(workspace: WorkspaceRef): List<String> = directoryOf(workspace).list().orEmpty().toList()

    private fun scratchOf(workspace: WorkspaceRef): List<String> =
        checkNotNull(File(directoryOf(workspace), Workspace.SCRATCH).list()) { "scratch/ absent" }.toList()

    private fun ranIn(workspace: WorkspaceRef): Boolean = File(directoryOf(workspace), ProbeTools.RAN).exists()

    /** Le mode d'enregistrement que la sonde a reçu. */
    private fun modeIn(workspace: WorkspaceRef): String = File(directoryOf(workspace), ProbeTools.RAN).readText()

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
        const val ROUNDS = 3

        /** Une tâche de [Probe.READ_INPUT] ouvre son entrée trois fois : au plan, à l'exécution, puis la sonde. */
        const val OPENINGS_PER_ROUND = 3
        const val CRASH_ROUNDS = 3

        // Les documents du corpus (corpus/README.md), et ce que Pivoter leur fait (corpus/p6/plan.json).
        /** Ni signé ni chiffré : réécrit, rien à accepter. */
        const val PLAIN = "texte-latin.pdf"

        /** « Ajouts seulement » sans signature : ajout, historique gardé à accepter. */
        const val APPEND_ONLY = "p6/ajouts-seulement.pdf"

        /** Signé : ajout, la version signée gardée (un avis). */
        const val SIGNED = "p6/approbation.pdf"

        /** Certifié P = 1 : refusé. */
        const val CERTIFIED = "p6/certifie-p1.pdf"

        /** AES-128, à mot de passe utilisateur, qui ne lui permet pas l'assemblage. */
        const val ENCRYPTED = "chiffre-aes-128.pdf"
    }
}
