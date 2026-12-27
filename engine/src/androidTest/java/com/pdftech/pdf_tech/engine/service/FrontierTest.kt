package com.pdftech.pdf_tech.engine.service

import android.content.ComponentName
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.job.Phase
import com.pdftech.pdf_tech.engine.job.StepProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Le contrat d'un processus à l'autre (docs/03-ARCHITECTURE.md §3, §13, §18 étape 2) : la vraie enveloppe et son
 * étape, la vraie demande scellée, les vraies issues, la progression, l'annulation, le chien de garde et les morts de
 * chaque côté, entre le processus du test (l'appli) et `:probe` ([FrontierHarness]).
 */
internal class FrontierTest : FrontierHarness() {

    @Test
    fun aValueCrossesTypedAsTheRequestAnnouncesIt() {
        assertThat(outcome(Probe.DONE)).isEqualTo(Outcome.Done(Outputs(listOf(OutputFile(OUTPUT, OutputKind.PDF)))))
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
     * Un débordement de pile dans l'outil vient du document, comme à l'ouverture : `COSWriter` ou `WrittenSize`
     * descendent dans ses objets. Le document est refusé, illisible, et `:pdf` vit (D-061, E4, T3).
     */
    @Test
    fun aStackOverflowInTheToolRefusesTheDocumentAndTheEngineLivesOn() {
        outcome(Probe.DONE)
        val pid = pidOf(PROBE)

        assertThat(outcome(Probe.OVERFLOWS_THE_STACK)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    /**
     * Une issue trop grosse pour un appel `oneway` n'est pas perdue chez une appli vivante : la tâche finit en échec,
     * et `:pdf` vit. Perdue, la collecte attendrait toujours. Ici, le vrai refus de la garde : des milliers de champs
     * aux noms longs, tous verrouillés par une signature.
     */
    @Test
    fun anOutcomeTooLargeToCrossFailsTheJobAndTheEngineLivesOn() {
        outcome(Probe.DONE)
        val pid = pidOf(PROBE)

        assertThat(outcome(request(Probe.HUGE), opener(Corpus.file(ALL_FIELDS_LOCKED))))
            .isEqualTo(Outcome.Failed(Failure.Internal))
        assertThat(pidOf(PROBE)).isEqualTo(pid)
    }

    /**
     * L'outil est tenu au contrat de la progression (R-09, D-060 décision 8) : la porte de l'étape ne le voit plus, la
     * progression de l'outil n'étant qu'une phase de l'étape. Un recul, un total dépassé ou changé est une erreur de
     * programmation.
     */
    @Test
    fun aProgressThatGoesBackIsAProgrammingError() {
        assertThat(outcome(Probe.BAD_PROGRESS)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun aProgressBeyondItsTotalIsAProgrammingError() {
        assertThat(outcome(Probe.PROGRESS_BEYOND_ITS_TOTAL)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    @Test
    fun aProgressThatChangesItsTotalIsAProgrammingError() {
        assertThat(outcome(Probe.PROGRESS_WITH_TWO_TOTALS)).isEqualTo(Outcome.Failed(Failure.Internal))
    }

    /**
     * La progression d'un `run` se compte en millièmes de l'étape : monotone, sur ce total fixe, elle va au-delà du
     * début de la modification (l'outil y dit ses pages), et un `Done` la donne entière, avant l'issue (R-09, D-060
     * décision 8).
     */
    @Test
    fun progressIsMonotoneAndTheOutcomeComesLast() {
        val events = events(accepted(request(Probe.PROGRESS)))

        val progress = events.dropLast(1).map { it as JobEvent.Progress }
        val steps = StepProgress.ofRun { _, _ -> }
        val modifying = steps.startOf(Phase.MODIFY) + 1 until steps.startOf(Phase.AFTER)
        assertThat(progress.map { it.total }.toSet()).containsExactly(StepProgress.TOTAL)
        assertThat(progress.map { it.done }).isInStrictOrder()
        assertThat(progress.count { it.done in modifying }).isAtLeast(1)
        assertThat(progress.last().done).isEqualTo(StepProgress.TOTAL)
        assertThat(finished(events)).isInstanceOf(Outcome.Done::class.java)
    }

    /**
     * Le `Done` donne le total dans chaque mode d'enregistrement (R-09, D-060 décision 8). En incrémental, l'écriture
     * compte ses octets sur une borne qui la dépasse, et ne finit pas sa phase : c'est la fin de l'étape qui la donne.
     */
    @Test
    fun aDoneRunEndsAtItsTotalInEachSaveMode() {
        for (file in listOf(PLAIN, APPEND_ONLY)) {
            val inputs = opener(Corpus.file(file))
            val plan = (plan(request(Probe.PROGRESS), inputs) as Outcome.Done).value.acceptingAll()

            val events = events(plan, inputs)

            assertThat(finished(events)).isInstanceOf(Outcome.Done::class.java)
            assertThat(events.dropLast(1).last()).isEqualTo(JobEvent.Progress(StepProgress.TOTAL, StepProgress.TOTAL))
        }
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

        assertThat(events.dropLast(1).last()).isEqualTo(JobEvent.Progress(StepProgress.TOTAL, StepProgress.TOTAL))
        assertThat(events.last()).isInstanceOf(JobEvent.Finished::class.java)
    }

    /**
     * Une progression que la porte retient encore quand la tâche finit ne part jamais après l'issue (§4) : la fin de
     * la tâche ferme la porte. Vu dans ce processus, sur un écouteur qui note tout ; l'heure est figée, et le test tient
     * le rendez-vous de la porte.
     */
    @Test
    fun aProgressHeldBackIsNeverSentAfterTheOutcome() {
        val heard = CopyOnWriteArrayList<String>()
        val pending = CopyOnWriteArrayList<() -> Unit>()
        val listener = object : IJobListener.Stub() {
            override fun progress(done: Int, total: Int) {
                heard += "progression $done"
            }

            override fun finished(result: JobResult) {
                heard += "issue"
            }
        }
        val frozen = object : ServiceTime {
            override fun now() = 0L

            override fun later(delayMillis: Long, action: () -> Unit) {
                pending += action
            }
        }
        val job = jobInThisProcess(listener, frozen)

        job.progress(1, 10)
        job.progress(2, 10)
        job.finish(JobEnd.Cancelled)
        pending.forEach { it() }

        assertThat(pending).hasSize(1)
        assertThat(heard).containsExactly("progression 1", "issue").inOrder()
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

    /**
     * Des délais de grâce qui n'expirent pas pendant le test, celui du client et celui du service ([PatientProbeService]) :
     * seul le client peut y arrêter `:pdf`, et seulement pour le tas épuisé. Avec le délai de la sonde, le service s'arrête
     * lui-même au bout d'une seconde, et cacherait un client qui ne le fait pas (vu par le banc, D-061, E4).
     */
    @Test
    fun aCancelledJobThatRunsOutOfMemoryGetsTheEngineStopped() {
        val process = EngineProcess(context, ComponentName(context, PatientProbeService::class.java)).heldByTheTest()
        val patient = engineJobs(NEVER_MILLIS, process)
        outcome(Probe.DONE, on = patient)
        val pid = checkNotNull(pidOf(PROBE))

        leaveOnFirstProgress(Probe.OOM_WHEN_CANCELLED, on = patient)

        assertThat(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()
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

    /** Lancée aussitôt après un plantage de `:pdf`, la tâche suivante part dans un neuf ([EngineProcess]). */
    @Test
    fun aJobLaunchedRightAfterACrashRunsInAFreshEngine() {
        repeat(CRASH_ROUNDS) {
            assertThat(outcome(Probe.DIE)).isEqualTo(Outcome.Failed(Failure.EngineStopped))
            assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        }
    }

    /**
     * Rien d'un document ne reste à la tâche suivante, dans le même `:pdf` : les noms que PdfBox a lus sont oubliés, et
     * un manque de mémoire dit ce qui manque au document de la tâche (D-060, F4).
     */
    @Test
    fun theNamesReadByAJobDoNotOutliveIt() {
        val leaving = workspaceOf(Probe.LEAVES_A_NAME)
        assertThat(outcome(Probe.LEAVES_A_NAME.request(leaving))).isInstanceOf(Outcome.Done::class.java)
        val pid = checkNotNull(pidOf(PROBE))
        val looking = workspaceOf(Probe.LOOKS_FOR_THE_NAME)
        assertThat(outcome(Probe.LOOKS_FOR_THE_NAME.request(looking))).isInstanceOf(Outcome.Done::class.java)

        assertThat(pidOf(PROBE)).isEqualTo(pid)
        assertThat(seenIn(leaving)).containsExactly("gardé")
        assertThat(seenIn(looking)).containsExactly("oublié")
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
     * De même du manque de mémoire qu'Android déguise en `NullPointerException` dans `String.getBytes` (D-061, E5) : sa
     * forme seule, sur tout appareil.
     */
    @Test
    fun aLackOfMemoryInTheFormAndroidGivesItSaysSoAndTheNextJobRunsInAFreshOne() {
        outcome(Probe.DONE)
        val pid = checkNotNull(pidOf(PROBE))

        assertThat(outcome(Probe.DISGUISED_OOM)).isEqualTo(Outcome.Failed(Failure.OutOfMemory))

        assertThat(outcome(Probe.DONE)).isInstanceOf(Outcome.Done::class.java)
        assertThat(pidOf(PROBE)).isNotEqualTo(pid)
    }

    /**
     * Le vrai manque d'un encodage sur un tas épuisé, comme `COSWriter` en a eu sur le S9, se dit `OutOfMemory` quelle
     * que soit sa forme. Jusqu'à Android 10, c'est la `NullPointerException` (observé sur l'API 26 et le S9, API 29).
     */
    @Test
    fun aLackOfMemoryWhileEncodingSaysSoWhateverFormItTakes() {
        val encoding = workspaceOf(Probe.OOM_IN_GET_BYTES)

        assertThat(outcome(Probe.OOM_IN_GET_BYTES.request(encoding))).isEqualTo(Outcome.Failed(Failure.OutOfMemory))

        val form = seenIn(encoding).single()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            assertThat(form).isEqualTo(NullPointerException::class.java.name)
        } else {
            assertThat(form).isAnyOf(NullPointerException::class.java.name, OutOfMemoryError::class.java.name)
        }
    }

    /**
     * Un `:pdf` épuisé ne commence plus rien : la tâche qui attendait la voie finit en `EngineStopped`, sans avoir
     * tourné. Le client, ici, n'arrête pas `:pdf` à l'issue (ses écouteurs ne font que la noter) : `:pdf` s'arrête seul
     * après la grâce (D-061, E4, T1).
     */
    @Test
    fun anExhaustedEngineStartsNothingMoreAndStopsItself() {
        val exhausting = accepted(request(Probe.OOM))
        val queuedWorkspace = workspaceOf(Probe.DONE)
        val queued = accepted(Probe.DONE.request(queuedWorkspace))
        val plans = listOf(exhausting, queued)
        val sources = plans.map { InputSource(it.request.inputs, readsDocument) }
        val link = EngineConnection(context, service)
        try {
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            val pid = checkNotNull(pidOf(PROBE))
            val (first, second) = plans.zip(sources).mapIndexed { index, (plan, source) ->
                engine.startedRaw(RAW_JOB_IDS + index, plan, source)
            }

            runBlocking {
                withTimeout(TIMEOUT_MILLIS) {
                    assertThat(first.await()).isEqualTo(JobEnd.Failed(Failure.OutOfMemory))
                    assertThat(second.await()).isEqualTo(JobEnd.Failed(Failure.EngineStopped))
                }
            }
            assertThat(ranIn(queuedWorkspace)).isFalse()
            assertThat(waitUntil(ProbeService.GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != pid }).isTrue()
        } finally {
            sources.forEach(InputSource::close)
            link.close()
        }
    }

    /**
     * Délié pendant une tâche, le service est détruit, et la liaison suivante en crée un neuf, avec son binder, dans le
     * même `:pdf`. Sa tâche attend la voie unique : deux voies, et la sonde la ferait échouer. Le client ne délie pas une
     * tâche en cours (D-063, A2) : ici, le lien est celui du test.
     */
    @Test
    fun aBinderBornOfARebindingSharesTheOneToolLane() {
        val free = unheldJobs()
        val plan = accepted(request(Probe.SLOW), on = free)
        val binders = bindersIn(free)
        val inTheTool = CompletableDeferred<Unit>()
        InputSource(plan.request.inputs, readsDocument).use { source ->
            val slow = EngineConnection(context, service).use { link ->
                runBlocking {
                    withTimeout(TIMEOUT_MILLIS) {
                        val engine = checkNotNull(link.ready())
                        engine.startedRaw(RAW_JOB_IDS, plan, source, inTheTool).also { inTheTool.await() }
                    }
                }
            }

            // Un binder pour le lien du test, un pour chaque étape de la tâche qui suit.
            assertThat(bindersIn(free)).isEqualTo(binders + 1 + STAGES)
            assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { slow.await() } }).isInstanceOf(JobEnd.Done::class.java)
        }
    }

    /**
     * `:pdf` n'est lié que pendant qu'une tâche dure (D-063, A2) : le plan puis l'exécution ont chacun leur lien, donc
     * leur binder. Une tâche abandonnée garde le sien jusqu'à sa fin : le plan suivant, qui attend la voie derrière elle,
     * le partage.
     */
    @Test
    fun theEngineIsBoundOnlyWhileAJobLasts() {
        val free = unheldJobs()
        val binders = bindersIn(free)
        assertThat(bindersIn(free)).isEqualTo(binders + STAGES)

        leaveOnFirstProgress(Probe.LINGERS_WHEN_CANCELLED, on = free)

        // Le plan et l'exécution de la tâche abandonnée, puis l'exécution de la suivante ; son plan partage le lien.
        assertThat(bindersIn(free)).isEqualTo(binders + STAGES + STAGES + 1)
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

    /** Un client que le test ne tient pas : entre deux tâches, rien ne lie `:probe`, comme en production. */
    private fun unheldJobs() = engineJobs(GRACE_MILLIS, EngineProcess(context, service))

    /**
     * Exécute [plan] par le binder seul, sans client : sa fin, que rien d'autre ne suit. [inTheTool] se dit quand il
     * tourne dans l'outil.
     */
    private fun IEngineService.startedRaw(
        id: Long,
        plan: AcceptedPlan<Outputs>,
        source: InputSource,
        inTheTool: CompletableDeferred<Unit> = CompletableDeferred(),
    ): CompletableDeferred<JobEnd> {
        val end = CompletableDeferred<JobEnd>()
        val listener = JobListener(
            onProgress = { done, total -> if (JobEvent.Progress(done, total).isInTheTool()) inTheTool.complete(Unit) },
            onFinished = { end.complete(it) },
        )
        start(JobRequest(id, plan.request, JobStage.Run(plan.seen, plan.fingerprint, plan.consented)), source, listener)
        return end
    }

    /** Fait le plan de la tâche, l'exécute en arrière-plan, et rend la main quand elle tourne dans l'outil. */
    private suspend fun runningInBackground(probe: Probe, on: EngineJobs): Deferred<List<JobEvent<Outputs>>> =
        runningInTheTool((on.check(request(probe), readsDocument) as Outcome.Done).value.acceptingAll(), on)

    /** Le nombre de binders du service créés dans `:probe`, que la tâche attende la voie ou non. */
    private fun bindersIn(on: EngineJobs): Int {
        val workspace = workspaceOf(Probe.BINDERS)
        assertThat(outcome(Probe.BINDERS.request(workspace), on = on)).isInstanceOf(Outcome.Done::class.java)
        return seenIn(workspace).single().toInt()
    }

    private companion object {
        /** Les numéros des tâches lancées par le binder seul ; [EngineJobs] tire les siens au hasard. */
        const val RAW_JOB_IDS = 1L
        const val SLOW_COLLECTOR_MILLIS = 1_000L

        /** Le plan, puis l'exécution : les étapes d'une tâche menée au bout, un lien chacune. */
        const val STAGES = 2

        /** Android relance un service lié mort après une seconde, la première fois. */
        const val RESTART_MILLIS = 3_000L
        const val CRASH_ROUNDS = 3
    }
}
