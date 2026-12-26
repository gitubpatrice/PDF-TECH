package com.pdftech.pdf_tech.engine.client

import android.os.Parcel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * L'écouteur d'une tâche de session, côté appli (D-062, D.2.3) : ses morceaux attendent dans [parts], dans leur ordre, que
 * l'appelant les prenne, puis [parts] se ferme ; sa fin est [end], la première dite, par `:pdf` ou par le client qui
 * constate son arrêt ([finish]). La file n'a pas de borne à elle : `:pdf` n'envoie pas de cinquième morceau sans accusé.
 */
internal class SessionTaskListener : ISessionTaskListener.Stub() {
    private val received = Channel<SessionPart>(Channel.UNLIMITED)
    private val ended = CompletableDeferred<SessionTaskEnd>()

    val parts: ReceiveChannel<SessionPart> get() = received

    val end: Deferred<SessionTaskEnd> get() = ended

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun partial(part: TaskPart) {
        received.trySend(part.part)
    }

    override fun finished(end: TaskEnd) = finish(end.end)

    /** La tâche a fini par [end], si rien ne l'a dit avant. */
    fun finish(end: SessionTaskEnd) {
        ended.complete(end)
        received.close()
    }
}
