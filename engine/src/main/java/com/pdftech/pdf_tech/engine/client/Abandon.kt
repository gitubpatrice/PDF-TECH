package com.pdftech.pdf_tech.engine.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Le client a cessé d'attendre [end], la fin de la demande [id] (une tâche, l'ouverture d'une session) : `:pdf` est prié
 * de l'arrêter, et elle finira à son prochain point d'annulation, sous le chien de garde ([watch]).
 *
 * [settle] reçoit la fin, ou rien après l'arrêt, pour défaire ce qu'elle aurait laissé : une session ouverte après que
 * le client a cessé de l'attendre se ferme. Une fin arrivée avant l'abandon lui est remise aussitôt.
 */
internal fun <T : Any> CoroutineScope.abandon(
    link: EngineConnection,
    id: Long,
    end: Deferred<T>,
    graceMillis: Long,
    settle: (T?) -> Unit = {},
) {
    if (!end.isCompleted) link.cancel(id)
    watch(link, graceMillis, { end.await() }, settle)
}

/**
 * Le chien de garde (R-10) : la fin d'un travail de `:pdf` que le client a prié de s'arrêter (une tâche annulée, une
 * session fermée), attendue au plus [graceMillis] ([end]) ; au-delà, `:pdf` est arrêté. C'est la seule issue face à un
 * appel natif bloqué, ou à une boucle sans point d'annulation. Il vit dans la portée qui l'appelle, celle de l'appli :
 * il survit à l'écran quitté. [settle] reçoit la fin, ou rien après l'arrêt.
 */
internal fun <T : Any> CoroutineScope.watch(
    link: EngineConnection,
    graceMillis: Long,
    end: suspend () -> T,
    settle: (T?) -> Unit = {},
) {
    launch {
        val reached = withTimeoutOrNull(graceMillis) { end() }
        if (reached == null) link.stop(StopCause.Watchdog)
        settle(reached)
    }
}
