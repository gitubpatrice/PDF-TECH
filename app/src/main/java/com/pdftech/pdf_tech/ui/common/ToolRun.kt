package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.work.WorkLease
import com.pdftech.pdf_tech.engine.client.Engine
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.IOException

/** Ce qu'un outil apporte à [ToolRun] : ses entrées, sa demande dans un espace de travail, et le nom de ses sorties. */
class ToolTask(
    val inputs: InputOpener,
    val request: (WorkspaceRef) -> ToolRequest<Outputs>,
    /** Appelé au moment d'enregistrer : le nom de l'entrée a eu le temps d'arriver. */
    val names: (Outputs) -> List<NamedOutput>,
)

/**
 * La suite d'un outil, la même pour tous (D-063, F1 et F8) : vérifier, faire accepter ce que le travail coûte, exécuter,
 * enregistrer. Elle n'est écrite qu'ici, et elle seule accepte un plan, après l'avoir montré (R-12).
 *
 * Tenue par un ViewModel, dont [scope] est la portée, sur un seul fil : l'état ne change que là. Chaque essai a son espace
 * de travail ([lease]), gardé jusqu'à l'essai suivant ou à la fermeture : « Enregistrer sous… » y relit la sortie, jamais
 * le fichier publié, que l'utilisateur pourrait choisir comme destination.
 */
class ToolRun(
    private val scope: CoroutineScope,
    private val engine: Engine,
    private val lease: suspend () -> WorkLease,
    private val publish: suspend (WorkspaceRef, List<NamedOutput>, Destination) -> PublishResult,
) : AutoCloseable {
    private val current = MutableStateFlow<ToolState>(ToolState.Ready())
    private var attempt: Attempt? = null
    private var working: Job? = null

    val state: StateFlow<ToolState> = current.asStateFlow()

    /** Commence [task] ; sans effet si un essai est en route : un double appui n'en lance qu'un. */
    fun start(task: ToolTask) {
        if (current.value !is ToolState.Ready) return
        work(ToolState.Checking, otherwise = ToolState.Ready()) {
            close()
            val space = try {
                lease()
            } catch (expected: IOException) {
                // L'espace de travail ne se crée pas : le stockage est plein.
                current.value = ToolState.Ready(ToolProblem.Failed(Failure.StorageFull))
                return@work
            }
            val started = Attempt(task, space)
            attempt = started
            check(started, changed = false)
        }
    }

    /** L'utilisateur accepte ce que l'écran lui montre, et rien d'autre. */
    fun accept() {
        val shown = current.value as? ToolState.Consent ?: return
        val accepted = checkNotNull(attempt) { "un accord demandé sans essai" }
        val plan = checkNotNull(accepted.plan) { "un accord demandé sans plan" }
        work(ToolState.Running(null), otherwise = ToolState.Ready()) { run(accepted, plan.accept(shown.terms.consequences)) }
    }

    /** Enregistre la sortie, déjà faite, dans [destination] : une autre, ou la même après un échec. */
    fun save(destination: Destination) {
        val finished = current.value as? ToolState.Finished ?: return
        val done = attempt ?: return
        work(ToolState.Publishing, otherwise = finished) { save(done, destination, finished.saved) }
    }

    /** Arrête ce qui est en route, ou refuse l'accord. Trop tard pour une sortie déjà enregistrée : l'écran le dira. */
    fun cancel() {
        when (current.value) {
            is ToolState.Consent -> current.value = ToolState.Ready()
            is ToolState.Working -> {
                current.value = ToolState.Cancelling
                working?.cancel()
            }
            is ToolState.Ready, is ToolState.Finished -> Unit
        }
    }

    /** Revient aux réglages, le résultat lu ou le document changé ; l'essai s'oublie, mots de passe compris. */
    fun restart() {
        if (current.value is ToolState.Working) return
        close()
        current.value = ToolState.Ready()
    }

    /** Rend l'espace de travail : l'écran s'en va, ou un autre essai commence. */
    override fun close() {
        attempt?.lease?.close()
        attempt = null
    }

    /** Fait [block] ; annulé, l'écran revient à [otherwise] une fois que tout s'est arrêté, retraits compris. */
    private fun work(first: ToolState, otherwise: ToolState, block: suspend () -> Unit) {
        current.value = first
        working = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                current.value = otherwise
                throw cancelled
            }
        }
    }

    private suspend fun check(attempt: Attempt, changed: Boolean) {
        current.value = ToolState.Checking
        when (val outcome = engine.check(attempt.request, attempt.task.inputs)) {
            is Outcome.Refused -> current.value = ToolState.Ready(ToolProblem.Refused(outcome.reasons))
            is Outcome.Failed -> current.value = ToolState.Ready(ToolProblem.Failed(outcome.failure))
            is Outcome.Done -> {
                val plan = outcome.value
                val nothingToSay = plan.terms.consequences.isEmpty() && plan.terms.notices.isEmpty()
                attempt.plan = plan
                // Un document qui vient de changer se montre toujours : une autre appli qui l'écrit sans cesse ferait
                // sinon tourner l'outil sans l'utilisateur.
                if (nothingToSay && !changed) {
                    run(attempt, plan.accept(emptySet()))
                } else {
                    current.value = ToolState.Consent(plan.terms, changed)
                }
            }
        }
    }

    private suspend fun run(attempt: Attempt, plan: AcceptedPlan<Outputs>) {
        current.value = ToolState.Running(null)
        val last = engine.run(plan, attempt.task.inputs)
            .onEach { event -> if (event is JobEvent.Progress) current.value = ToolState.Running(event) }
            .last() as JobEvent.Finished
        when (val outcome = last.outcome) {
            is Outcome.Failed -> current.value = ToolState.Ready(ToolProblem.Failed(outcome.failure))
            is Outcome.Refused ->
                if (Refusal.PlanChanged in outcome.reasons) {
                    check(attempt, changed = true)
                } else {
                    current.value = ToolState.Ready(ToolProblem.Refused(outcome.reasons))
                }
            is Outcome.Done -> {
                attempt.outputs = outcome.value
                save(attempt, Destination.AppFolder(), earlier = null)
            }
        }
    }

    /** Un enregistrement manqué garde [earlier], ce qu'un précédent a réussi. */
    private suspend fun save(attempt: Attempt, destination: Destination, earlier: Saved?) {
        current.value = ToolState.Publishing
        val outputs = attempt.task.names(checkNotNull(attempt.outputs) { "enregistrer avant d'exécuter" })
        val name = outputs.first().name
        current.value = when (val result = publish(attempt.lease.workspace, outputs, destination)) {
            is PublishResult.Published -> ToolState.Finished(name, Saved(result.files, destination), problem = null)
            is PublishResult.NotPublished -> ToolState.Finished(name, earlier, result)
        }
    }

    /** Un essai : sa tâche, son espace, puis ce qu'il a obtenu. */
    private class Attempt(val task: ToolTask, val lease: WorkLease) {
        val request: ToolRequest<Outputs> = task.request(lease.workspace)
        var plan: Plan<Outputs>? = null
        var outputs: Outputs? = null
    }
}
