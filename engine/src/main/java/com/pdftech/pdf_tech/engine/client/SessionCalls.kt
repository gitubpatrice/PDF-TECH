package com.pdftech.pdf_tech.engine.client

import android.os.RemoteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

/**
 * Les appels des sessions à `:pdf`, chacun sous son délai (D-062, B7 ; B.4, point 6), tenus dans [scope], la portée de
 * l'appli, pas dans celle de l'appelant : un appelant annulé (la page quittée) n'emporte pas le délai, et un appel
 * bloqué doit finir sans lui.
 *
 * Un rendu ([call]) : sur [io], un appel Binder qui attend l'image, sous une échéance de [renderMillis]. Passé ce délai,
 * `:pdf` est arrêté ([StopCause.RenderDeadline]) : un rendu ne s'interrompt pas, et l'attendre sans fin figerait `:pdf`.
 * La marque du passage en cours dit à qui l'arrêt est imputé. Le prix accepté (D-062, précisions de B.3.2) : un appel
 * qui passe son échéance hors de tout passage natif, pendant l'envoi de son image par exemple, alors qu'une autre
 * session est dans PdfRenderer, fait imputer l'arrêt à la page de celle-ci, que sa marque nomme. Il faut pour cela un
 * appel quatre fois plus long que le plus long mesuré.
 *
 * Une fermeture ([closed]) : la fin de la session attendue au plus [graceMillis] + [renderMillis], le temps de finir
 * son rendu en vol et d'annuler son analyse ([Frontier.RELEASE_MILLIS]), sous le chien de garde d'une tâche annulée
 * ([watch]) : une analyse bloquée hors de tout point d'annulation garderait sinon la session, et ses places, sans fin.
 *
 * Une tâche ([task]) : sa fin attendue sans délai, un gros document prenant son temps ; abandonnée par l'appelant, elle
 * s'annule sur la session, sous le même chien de garde ([graceMillis]).
 */
internal class SessionCalls(
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val renderMillis: Long,
    private val graceMillis: Long,
) {
    private val releaseMillis = graceMillis + renderMillis
    private val ids = AtomicLong()

    /** La session de [link] fermée : sa fin ([ended]) doit venir à temps, sinon `:pdf` est arrêté (`Watchdog`). */
    fun closed(link: EngineConnection, ended: suspend () -> Any) = scope.watch(link, releaseMillis, ended)

    /**
     * [call], un appel à `:pdf` sous [link], fait sur [io] sous l'échéance. Son résultat est remis à [discard] quand
     * l'appelant a été annulé pendant l'appel.
     */
    suspend fun <T : Any> call(link: EngineConnection, discard: (T) -> Unit, call: () -> T): T =
        withContextOrDiscard(io, discard) {
            val inFlight = AtomicBoolean(true)
            val deadline = scope.launch {
                delay(renderMillis)
                // L'appel revenu entre-temps n'arrête rien : la marque d'un passage qui commence ailleurs serait lue.
                if (inFlight.compareAndSet(true, false)) link.stop(StopCause.RenderDeadline)
            }
            try {
                call()
            } finally {
                inFlight.set(false)
                deadline.cancel()
            }
        }

    /**
     * La fin de la tâche [demand] de la session [remote], servie sous [link] ; [onPart] en reçoit chaque morceau avant elle,
     * dans la coroutine de l'appelant, puis `:pdf` peut en envoyer un autre : un appelant lent retient la tâche. `:pdf`
     * arrêté, ou l'appel échoué, elle finit en [SessionTaskEnd.Unavailable].
     */
    suspend fun task(
        link: EngineConnection,
        remote: ISession,
        demand: SessionDemand,
        onPart: suspend (SessionPart) -> Unit,
    ): SessionTaskEnd {
        val id = ids.incrementAndGet()
        val listener = SessionTaskListener()
        val engineStopped = link.whenStopped { listener.finish(SessionTaskEnd.Unavailable) }
        var started = false
        try {
            // Assigné dans le bloc : une coroutine annulée au retour de l'appel sait qu'il est parti.
            withContext(io) { started = reached { remote.start(SessionTaskRequest(id, demand), listener) } }
            if (!started) listener.finish(SessionTaskEnd.Unavailable)
            for (part in listener.parts) {
                onPart(part)
                reached { remote.acknowledge(id) }
            }
            return listener.end.await()
        } finally {
            engineStopped.dispose()
            if (started && !listener.end.isCompleted) {
                scope.abandon(link, listener.end, graceMillis, { reached { remote.cancel(id) } })
            }
        }
    }

    /** [call] a atteint `:pdf` ; mort, son arrêt finit ce que l'appel demandait. */
    private inline fun reached(call: () -> Unit): Boolean = try {
        call()
        true
    } catch (expected: RemoteException) {
        false
    }
}

/**
 * [block] dans [context], son résultat remis à [discard] quand l'appelant a été annulé pendant qu'il tournait :
 * `withContext` lève alors, et le résultat (une image de plusieurs mégaoctets) serait perdu sans être rendu. Repris de
 * Read Files Tech (3f474a8, `PdfPageImages.kt:78-95`). Le bloc n'est pas interrompu : un appel au moteur ne s'interrompt
 * pas, et l'appelant annulé en attend la fin.
 */
private suspend fun <T : Any> withContextOrDiscard(
    context: CoroutineContext,
    discard: (T) -> Unit,
    block: suspend CoroutineScope.() -> T,
): T {
    var produced: T? = null
    try {
        return withContext(context) { block().also { produced = it } }
    } catch (cancelled: CancellationException) {
        produced?.let(discard)
        throw cancelled
    }
}
