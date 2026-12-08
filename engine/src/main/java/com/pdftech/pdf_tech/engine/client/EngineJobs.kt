package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Les tâches du moteur, côté appli (§3, §4). Chacune est un `Flow` froid : sa collecte démarre la tâche dans `:pdf`, en
 * reçoit la progression (regroupée : seule la dernière compte) puis l'issue, toujours le dernier événement ; une
 * collecte quittée avant la fin annule la tâche.
 *
 * Une tâche annulée qui ne rend pas la main dans [graceMillis] fait arrêter `:pdf` : c'est la seule issue face à un
 * appel natif bloqué (chien de garde, R-10). Il vit dans [scope], la portée de l'appli : il survit à l'écran quitté.
 *
 * Le lien avec `:pdf` reste établi jusqu'à [close] ; quand le délier faute de travail se décidera avec le squelette de
 * l'appli (§18, étape 3).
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

    fun <V : ToolValue> run(request: ToolRequest<V>, inputs: InputOpener): Flow<JobEvent<V>> = channelFlow {
        val id = ids.incrementAndGet()
        val link = connection()
        val end = CompletableDeferred<JobEnd>()
        val listener = JobListener(
            onProgress = { done, total -> trySend(JobEvent.Progress(done, total)) },
            onFinished = { end.complete(it) },
        )
        val engineStopped = link.whenStopped { end.complete(JobEnd.Failed(Failure.EngineStopped)) }
        var started = false
        try {
            val engine = link.ready()
            if (engine == null) {
                end.complete(JobEnd.Failed(Failure.EngineStopped))
            } else {
                try {
                    engine.start(JobRequest(id, request), InputSource(request.inputs, inputs), listener)
                    started = true
                } catch (expected: RemoteException) {
                    end.complete(JobEnd.Failed(Failure.EngineStopped))
                }
            }
            val result = end.await()
            // Le tas de `:pdf` est épuisé : son état n'est plus sûr. Le client l'arrête, l'issue déjà reçue (§3).
            if (result == JobEnd.Failed(Failure.OutOfMemory)) link.kill()
            send(JobEvent.Finished(result.toOutcome(request)))
        } finally {
            engineStopped.dispose()
            if (started && !end.isCompleted) abandon(link, id, end)
        }
    }.buffer(Channel.CONFLATED).flowOn(io)

    override fun close() {
        synchronized(this) { connection }?.close()
    }

    /** Le lien courant, ou un neuf si `:pdf` s'est arrêté sous l'ancien. */
    @Synchronized
    private fun connection(): EngineConnection =
        connection?.takeUnless { it.stopped } ?: EngineConnection(context, service).also { connection = it }

    /**
     * La collecte a cessé avant la fin : `:pdf` est prié d'arrêter la tâche, qui finira en `Cancelled` à son prochain
     * `checkpoint()`. Si elle ne finit pas dans le délai de grâce, `:pdf` est arrêté.
     */
    private fun abandon(link: EngineConnection, id: Long, end: Deferred<JobEnd>) {
        link.cancel(id)
        scope.launch {
            if (withTimeoutOrNull(graceMillis) { end.await() } == null) link.kill()
        }
    }
}
