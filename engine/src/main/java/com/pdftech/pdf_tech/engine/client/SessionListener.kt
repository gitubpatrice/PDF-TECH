package com.pdftech.pdf_tech.engine.client

import android.os.Parcel
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Refusal
import kotlinx.coroutines.CompletableDeferred

/**
 * L'écouteur d'une session, côté appli (D-062, B2) : comment son ouverture a fini ([opening]), puis l'accusé de sa
 * libération ([released]). C'est aussi le jeton du client : `:pdf` voit sa mort, et ferme la session.
 *
 * L'ouverture finit une fois : par `:pdf` (`opened`, `notOpened`), ou par son arrêt, que le client constate
 * ([engineStopped]) ; la première compte. Une session ouverte quand l'ouverture avait déjà fini autrement se ferme
 * aussitôt : personne ne la tiendrait.
 */
internal class SessionListener(private val link: EngineConnection) : ISessionListener.Stub() {
    val opening = CompletableDeferred<SessionOpening>()
    val released = CompletableDeferred<Unit>()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun opened(session: ISession, pages: Int, firstPage: PageSize) {
        val opened = SessionOpening.Opened(session, pages, firstPage)
        if (!opening.complete(opened)) opened.discard()
    }

    override fun notOpened(result: JobResult) {
        // L'issue d'abord : l'arrêt qui suit finirait l'ouverture en `EngineStopped` ([engineStopped], sur un autre fil),
        // et l'appli rejouerait un fichier refusé.
        opening.complete(SessionOpening.NotOpened(result.end))
        // À la réception, comme pour une tâche : le client arrête un `:pdf` épuisé, ou dont PdfRenderer est perdu, même
        // pour une ouverture qu'il a abandonnée (§3, B6).
        if (result.end.exhaustsEngine) link.stop(StopCause.Exhausted)
        if (result.spoilsRenderer) link.stop(StopCause.RendererSpoiled)
    }

    override fun released() {
        released.complete(Unit)
    }

    /**
     * `:pdf` s'est arrêté, ou n'a pas reçu la demande : l'ouverture finit, si elle n'a pas fini, en `EngineStopped` ; en
     * `Unreadable` si la mort lui est imputée ([blamed], lu si elle n'a pas fini) : `:pdf` est mort pendant que
     * PdfRenderer ouvrait le document (B.3), que l'appli ne doit pas rouvrir en boucle.
     */
    fun engineStopped(blamed: () -> Boolean) {
        if (opening.isCompleted) return
        val end = if (blamed()) JobEnd.Refused(listOf(Refusal.Unreadable)) else JobEnd.Failed(Failure.EngineStopped)
        opening.complete(SessionOpening.NotOpened(end))
    }
}

/** Comment l'ouverture d'une session a fini, vue du client. */
internal sealed interface SessionOpening {
    /** Ouverte dans `:pdf`, servie par [remote] ; le nombre de pages et la taille de la première sont de PdfRenderer. */
    class Opened(val remote: ISession, val pages: Int, val firstPage: PageSize) : SessionOpening {
        /** Ferme une session que personne ne prend : le client a cessé d'attendre son ouverture. */
        fun discard() = remote.closeQuietly()
    }

    class NotOpened(val end: JobEnd) : SessionOpening {
        /** L'issue que voit l'appli. */
        fun toOutcome(): Outcome<Nothing> = when (end) {
            is JobEnd.Refused -> Outcome.Refused(end.reasons)
            is JobEnd.Failed -> Outcome.Failed(end.failure)
            // Une ouverture ne rend ni plan ni valeur ; annulée, elle ne répond qu'à un client qui ne l'attend plus.
            is JobEnd.Planned, is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)
        }
    }
}

/** Ferme la session dans `:pdf`, sans attendre (`oneway`) ; s'il est mort, son arrêt l'a déjà finie. */
internal fun ISession.closeQuietly() {
    try {
        close()
    } catch (expected: RemoteException) {
        // `:pdf` est mort : il n'y a plus rien à fermer.
    }
}
