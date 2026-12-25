package com.pdftech.pdf_tech.engine.client

import android.os.Parcel
import kotlinx.coroutines.CompletableDeferred

/**
 * L'écouteur d'une tâche de session, côté appli (D-062, D.2.3) : ses morceaux vont à [onPart], sur un fil du Binder, dans
 * leur ordre ; sa fin est [end], la première dite, par `:pdf` ou par le client qui constate son arrêt.
 */
internal class SessionTaskListener(private val onPart: (SessionPart) -> Unit) : ISessionTaskListener.Stub() {
    val end = CompletableDeferred<SessionTaskEnd>()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun partial(part: TaskPart) = onPart(part.part)

    override fun finished(end: TaskEnd) {
        this.end.complete(end.end)
    }
}
