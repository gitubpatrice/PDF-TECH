package com.pdftech.pdf_tech.ui.common

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.work.WorkLease
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.io.IOException

/** La suite commune des outils (D-063, F1 et F8), contre un moteur et une porte écrits à la main. */
@OptIn(ExperimentalCoroutinesApi::class)
class ToolRunTest {
    private val engine = FakeEngine()
    private val leases = mutableListOf<String>()
    private val released = mutableListOf<String>()

    /** Ce que la porte répond, dans l'ordre ; vide, elle réussit. */
    private val answers = ArrayDeque<suspend () -> PublishResult>()
    private val destinations = mutableListOf<Destination>()

    @Test
    fun `an ordinary document takes one tap`() = runTest {
        val checked = CompletableDeferred<Outcome<PlanTerms>>()
        val events = Channel<JobEvent<Outputs>>()
        val published = CompletableDeferred<PublishResult>()
        engine.checks += { checked.await() }
        engine.runs(events.consumeAsFlow())
        answers += { published.await() }

        val run = toolRun().apply { start(TASK) }
        assertThat(run.state.value).isEqualTo(ToolState.Checking)
        checked.complete(Outcome.Done(PlanTerms()))
        assertThat(run.state.value).isEqualTo(ToolState.Running(null))
        events.send(JobEvent.Progress(1, 2))
        assertThat(run.state.value).isEqualTo(ToolState.Running(JobEvent.Progress(1, 2)))
        events.send(JobEvent.Finished(Outcome.Done(OUTPUTS)))
        events.close()
        assertThat(run.state.value).isEqualTo(ToolState.Publishing)
        published.complete(PUBLISHED)

        assertThat(run.state.value).isEqualTo(SAVED)
        assertThat(engine.consents).containsExactly(emptySet<Consequence>())
        assertThat(destinations).containsExactly(Destination.AppFolder())
    }

    /** Rien ne s'exécute avant l'accord, et l'accord porte ce qui a été montré, pas plus. */
    @Test
    fun `what the work costs is shown before it runs`() = runTest {
        val terms = PlanTerms(consequences = setOf(Consequence.HistoryKept), notices = setOf(Notice.SignedRevisionKept))
        engine.plans(terms)

        val run = toolRun().apply { start(TASK) }
        assertThat(run.state.value).isEqualTo(ToolState.Consent(terms, changed = false))
        assertThat(engine.consents).isEmpty()

        run.accept()
        assertThat(engine.consents).containsExactly(setOf(Consequence.HistoryKept))
        assertThat(run.state.value).isEqualTo(SAVED)
    }

    @Test
    fun `a notice alone is shown too`() = runTest {
        val terms = PlanTerms(notices = setOf(Notice.SignedRevisionKept))
        engine.plans(terms)

        val run = toolRun().apply { start(TASK) }

        assertThat(run.state.value).isEqualTo(ToolState.Consent(terms, changed = false))
    }

    @Test
    fun `a consent refused goes back to the settings`() = runTest {
        engine.plans(PlanTerms(consequences = setOf(Consequence.SignatureLost)))

        val run = toolRun().apply {
            start(TASK)
            cancel()
            accept()
        }

        assertThat(run.state.value).isEqualTo(ToolState.Ready())
        assertThat(engine.consents).isEmpty()
    }

    /** Un document qu'une autre appli réécrit sans cesse ne doit pas faire tourner l'outil sans l'utilisateur. */
    @Test
    fun `a document that changed is checked again, then always shown`() = runTest {
        engine.plans(PlanTerms(), PlanTerms())
        engine.runs(flowOf(JobEvent.Finished(Outcome.Refused(listOf(Refusal.PlanChanged)))), DONE)

        val run = toolRun().apply { start(TASK) }
        assertThat(run.state.value).isEqualTo(ToolState.Consent(PlanTerms(), changed = true))
        assertThat(engine.consents).hasSize(1)

        run.accept()
        assertThat(run.state.value).isEqualTo(SAVED)
    }

    @Test
    fun `a refusal and a failure come back to the settings with their reason`() = runTest {
        val refusal = listOf(Refusal.Unreadable)
        engine.checks += { Outcome.Refused(refusal) }
        engine.checks += { Outcome.Failed(Failure.OutOfMemory) }
        engine.plans(PlanTerms(), PlanTerms())
        engine.runs(
            flowOf(JobEvent.Finished(Outcome.Refused(refusal))),
            flowOf(JobEvent.Finished(Outcome.Failed(Failure.EngineStopped))),
        )
        val run = toolRun()

        val problems = List(4) {
            run.start(TASK)
            (run.state.value as ToolState.Ready).problem
        }

        assertThat(problems).containsExactly(
            ToolProblem.Refused(refusal),
            ToolProblem.Failed(Failure.OutOfMemory),
            ToolProblem.Refused(refusal),
            ToolProblem.Failed(Failure.EngineStopped),
        ).inOrder()
        assertThat(destinations).isEmpty()
    }

    @Test
    fun `a second tap starts nothing`() = runTest {
        engine.checks += { awaitCancellation() }

        toolRun().apply {
            start(TASK)
            start(TASK)
        }

        assertThat(leases).hasSize(1)
    }

    /** Annulé, l'outil n'est libre qu'une fois la tâche finie pour de vrai. */
    @Test
    fun `a cancelled run ends before the settings come back`() = runTest {
        val stopped = CompletableDeferred<Unit>()
        engine.plans(PlanTerms())
        engine.runs(
            flow {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { stopped.await() }
                }
            },
        )
        val run = toolRun().apply {
            start(TASK)
            cancel()
        }
        assertThat(run.state.value).isEqualTo(ToolState.Cancelling)

        stopped.complete(Unit)

        assertThat(run.state.value).isEqualTo(ToolState.Ready())
        assertThat(destinations).isEmpty()
    }

    /** L'annulation arrivée après le dernier geste de la porte : le fichier est là, l'écran le dit. */
    @Test
    fun `a cancellation that comes too late shows what is saved`() = runTest {
        val named = CompletableDeferred<Unit>()
        engine.plans(PlanTerms())
        answers += {
            withContext(NonCancellable) { named.await() }
            PUBLISHED
        }
        val run = toolRun().apply {
            start(TASK)
            cancel()
        }

        named.complete(Unit)

        assertThat(run.state.value).isEqualTo(SAVED)
    }

    /** La sortie faite se réenregistre depuis l'espace de travail, sans refaire le travail. */
    @Test
    fun `an output that could not be saved is not lost`() = runTest {
        engine.plans(PlanTerms())
        answers += { NOT_PUBLISHED }

        val run = toolRun().apply { start(TASK) }
        assertThat(run.state.value).isEqualTo(ToolState.Finished(NAME, saved = null, NOT_PUBLISHED))
        assertThat(released).isEmpty()

        run.save(Destination.AppFolder())
        assertThat(run.state.value).isEqualTo(SAVED)
        assertThat(engine.consents).hasSize(1)
    }

    /** « Enregistrer sous… » manqué, ou abandonné : le premier fichier reste montré. */
    @Test
    fun `a copy that fails keeps the first file`() = runTest {
        engine.plans(PlanTerms())
        answers += { PUBLISHED }
        answers += { NOT_PUBLISHED }
        answers += { awaitCancellation() }
        val run = toolRun().apply { start(TASK) }

        run.save(ELSEWHERE)
        val failed = ToolState.Finished(NAME, Saved(emptyList(), Destination.AppFolder()), NOT_PUBLISHED)
        assertThat(run.state.value).isEqualTo(failed)

        run.save(ELSEWHERE)
        run.cancel()
        assertThat(run.state.value).isEqualTo(failed)
    }

    @Test
    fun `each try has its own workspace, given back once it no longer serves`() = runTest {
        engine.plans(PlanTerms(), PlanTerms())
        val run = toolRun().apply { start(TASK) }
        assertThat(released).isEmpty()

        // Dès le retour aux réglages : l'essai porte les mots de passe du document que l'utilisateur vient de quitter.
        run.restart()
        assertThat(released).containsExactly(leases[0])
        run.start(TASK)
        assertThat(leases).hasSize(2)
        assertThat(released).hasSize(1)

        run.close()
        assertThat(released).containsExactlyElementsIn(leases).inOrder()
    }

    /** Après un échec, l'écran est aux réglages sans être passé par « recommencer » : l'essai suivant rend l'espace. */
    @Test
    fun `a try after a failure gives back the workspace of the one that failed`() = runTest {
        engine.checks += { Outcome.Failed(Failure.OutOfMemory) }
        engine.plans(PlanTerms())
        val run = toolRun().apply { start(TASK) }

        run.start(TASK)

        assertThat(leases).hasSize(2)
        assertThat(released).containsExactly(leases[0])
    }

    @Test
    fun `a workspace that cannot be made is a full storage`() = runTest {
        val run = ToolRun(this, engine, lease = { throw IOException("plein") }, publish = { _, _, _ -> PUBLISHED })

        run.start(TASK)
        testScheduler.advanceUntilIdle()

        assertThat(run.state.value).isEqualTo(ToolState.Ready(ToolProblem.Failed(Failure.StorageFull)))
    }

    private fun TestScope.toolRun(): ToolRun {
        return ToolRun(
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
            engine = engine,
            lease = {
                val name = "essai-${leases.size}"
                leases += name
                WorkLease(WorkspaceRef(name)) { released += name }
            },
            publish = { _, _, destination ->
                destinations += destination
                (answers.removeFirstOrNull() ?: { PUBLISHED })()
            },
        )
    }

    /** Répond aux vérifications et aux exécutions dans l'ordre où le test les a préparées. */
    private class FakeEngine : Engine {
        val checks = ArrayDeque<suspend () -> Outcome<PlanTerms>>()
        val consents = mutableListOf<Set<Consequence>>()
        private val events = ArrayDeque<Flow<JobEvent<Outputs>>>()

        fun plans(vararg terms: PlanTerms) {
            terms.forEach { checks += { Outcome.Done(it) } }
        }

        fun runs(vararg runs: Flow<JobEvent<Outputs>>) {
            events += runs
        }

        override suspend fun <V : ToolValue> check(request: ToolRequest<V>, inputs: InputOpener): Outcome<Plan<V>> =
            when (val outcome = checks.removeFirst()()) {
                is Outcome.Done -> Outcome.Done(planOf(request, outcome.value))
                is Outcome.Refused -> outcome
                is Outcome.Failed -> outcome
            }

        @Suppress("UNCHECKED_CAST")
        override fun <V : ToolValue> run(plan: AcceptedPlan<V>, inputs: InputOpener): Flow<JobEvent<V>> {
            consents += plan.consented
            return (events.removeFirstOrNull() ?: DONE) as Flow<JobEvent<V>>
        }

        override suspend fun openSession(
            input: InputRef,
            password: Password?,
            workspace: WorkspaceRef,
            analysis: Boolean,
            inputs: InputOpener,
        ): Outcome<Session> = error("aucun outil n'ouvre de session ici")

        /** Seul le client du moteur fabrique un plan ; ce faux client passe par la même porte, que Kotlin lui ferme. */
        @Suppress("UNCHECKED_CAST")
        private fun <V : ToolValue> planOf(request: ToolRequest<V>, terms: PlanTerms): Plan<V> =
            Plan::class.java.declaredConstructors.single().newInstance(request, terms, FileFingerprint(1, "0".repeat(64))) as Plan<V>
    }

    private companion object {
        const val NAME = "Contrat – pivoté.pdf"
        val OUTPUTS = Outputs(listOf(OutputFile("sortie.pdf", OutputKind.PDF)))
        val DONE = flowOf<JobEvent<Outputs>>(JobEvent.Finished(Outcome.Done(OUTPUTS)))
        val PUBLISHED = PublishResult.Published(emptyList())
        val NOT_PUBLISHED = PublishResult.NotPublished(PublishProblem.AccessLost, left = listOf("reste"))
        val SAVED = ToolState.Finished(NAME, Saved(emptyList(), Destination.AppFolder()), problem = null)
        val ELSEWHERE = Destination.AppFolder("ailleurs")
        val TASK = ToolTask(
            inputs = { _, _ -> InputOpening.Unavailable(InputProblem.NOT_FOUND) },
            request = { workspace -> RotatePages(InputRef(0), workspace, Rotation.QUARTER) },
            names = { outputs -> outputs.files.map { NamedOutput(it, NAME) } },
        )
    }
}
