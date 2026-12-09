package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Les tâches du moteur, côté appli (§3, §4) : [check] fait le plan d'une demande, [run] exécute un plan accepté (R-12).
 * Chaque étape est une tâche de `:pdf`, sur sa voie « outil », annulable : ouvrir un gros document prend du temps.
 *
 * L'exécution est un `Flow` froid : sa collecte démarre la tâche dans `:pdf`, en reçoit la progression puis l'issue,
 * toujours le dernier événement ; une collecte quittée avant la fin annule la tâche. Une collecte lente perd des
 * progressions intermédiaires, jamais la dernière, ni l'issue qui la suit.
 *
 * Une tâche annulée qui ne rend pas la main dans [graceMillis] fait arrêter `:pdf` : c'est la seule issue face à un
 * appel natif bloqué (chien de garde, R-10). Il vit dans [scope], la portée de l'appli : il survit à l'écran quitté.
 *
 * Le lien avec `:pdf` reste établi jusqu'à [close], après quoi aucune tâche ne se lance plus ; quand le délier faute de
 * travail se décidera avec le squelette de l'appli (§18, étape 3).
 */
internal class EngineJobs(
    private val context: Context,
    private val service: ComponentName,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val graceMillis: Long = Frontier.GRACE_MILLIS,
) : AutoCloseable {
    // Un point de départ au hasard : un `:pdf` qui survivrait au processus principal ne confond pas deux tâches.
    private val ids = AtomicLong(Random.nextLong())
    private var connection: EngineConnection? = null
    private var closed = false

    /**
     * Le plan de [request] : ce qui la refuse, ou ses termes, que l'écran montre avant d'exécuter. Aucune sortie. Une
     * coroutine annulée annule la tâche.
     */
    suspend fun <V : ToolValue> check(request: ToolRequest<V>, inputs: InputOpener): Outcome<Plan<V>> =
        task(request, JobStage.Check, inputs) { it.toPlan(request) }.last().let { finished ->
            (finished as JobEvent.Finished).outcome
        }

    /**
     * Exécute [plan], que `:pdf` refait d'abord (R-12) sur la copie de l'entrée que le plan a jugée ; la copie perdue,
     * sur l'entrée recopiée, qui doit avoir la même empreinte (D-057). Un plan accepté ne sert qu'une fois, pris à la
     * collecte : collecter de nouveau ce flux (`retry`, un `shareIn` relancé) lève, c'est une erreur de programmation.
     * Une exécution qui finit sans avoir tourné (`EngineStopped`) se relance d'un nouvel accord, `Plan.accept`.
     */
    fun <V : ToolValue> run(plan: AcceptedPlan<V>, inputs: InputOpener): Flow<JobEvent<V>> = flow {
        plan.claim()
        val stage = JobStage.Run(plan.seen, plan.fingerprint, plan.consented)
        emitAll(task(plan.request, stage, inputs) { it.toOutcome(plan.request) })
    }

    /** L'étape [stage] de [request] dans `:pdf` : sa progression, puis son issue, que [outcome] tire de sa fin. */
    private fun <T> task(
        request: ToolRequest<*>,
        stage: JobStage,
        inputs: InputOpener,
        outcome: (JobEnd) -> Outcome<T>,
    ): Flow<JobEvent<T>> = channelFlow {
        val id = ids.incrementAndGet()
        val link = connection()
        val end = CompletableDeferred<JobEnd>()
        val listener = JobListener(
            onProgress = { done, total -> trySend(JobEvent.Progress(done, total)) },
            onFinished = { result ->
                // À la réception, pas à la reprise de la collecte : elle a pu cesser entre-temps.
                if (result.exhaustsEngine) link.kill()
                end.complete(result)
            },
        )
        val source = InputSource(request.inputs, inputs)
        val engineStopped = link.whenStopped { listener.end(JobEnd.Failed(Failure.EngineStopped)) }
        var started = false
        try {
            started = start(link, JobRequest(id, request, stage), source, listener)
            if (!started) listener.end(JobEnd.Failed(Failure.EngineStopped))
            send(JobEvent.Finished(outcome(end.await())))
        } finally {
            engineStopped.dispose()
            source.close()
            if (started && !end.isCompleted) abandon(link, id, end)
        }
    }.buffer(LAST_PROGRESS_AND_OUTCOME, BufferOverflow.DROP_OLDEST).flowOn(io)

    override fun close() {
        synchronized(this) {
            closed = true
            connection
        }?.close()
    }

    /**
     * Le lien courant, ou un neuf si `:pdf` s'est arrêté sous l'ancien, ou si le client l'a arrêté : une fois le
     * processus oublié du système ([EngineConnection.awaitGone]).
     */
    private suspend fun connection(): EngineConnection {
        current()?.awaitGone()
        return synchronized(this) {
            current()?.takeUnless { it.stopped } ?: EngineConnection(context, service).also { connection = it }
        }
    }

    /**
     * Le lien courant. Lancer une tâche après [close] est une erreur de programmation ; la garde se relit après
     * l'attente de [connection], sinon un [close] venu pendant laisserait un lien neuf que rien ne délierait.
     */
    private fun current(): EngineConnection? = synchronized(this) {
        check(!closed) { "tâche lancée après la fermeture du client" }
        connection
    }

    /** Confie la tâche à `:pdf` ; faux s'il est arrêté, ou s'arrête avant de l'avoir admise. */
    private suspend fun start(
        link: EngineConnection,
        request: JobRequest,
        source: InputSource,
        listener: JobListener,
    ): Boolean {
        val engine = link.ready() ?: return false
        return try {
            engine.start(request, source, listener)
            true
        } catch (expected: RemoteException) {
            false
        }
    }

    /**
     * La collecte a cessé avant la fin : `:pdf` est prié d'arrêter la tâche, qui finira en `Cancelled` à son prochain
     * `checkpoint()`. Si elle ne finit pas dans le délai de grâce, `:pdf` est arrêté ; si elle finit sur un tas épuisé,
     * l'écouteur l'arrête à la réception, comme pour toute tâche.
     */
    private fun abandon(link: EngineConnection, id: Long, end: Deferred<JobEnd>) {
        link.cancel(id)
        scope.launch {
            withTimeoutOrNull(graceMillis) { end.await() } ?: link.kill()
        }
    }

    private companion object {
        /** La dernière progression et l'issue : le tampon perd les plus vieilles progressions, jamais ces deux-là. */
        const val LAST_PROGRESS_AND_OUTCOME = 2
    }
}
