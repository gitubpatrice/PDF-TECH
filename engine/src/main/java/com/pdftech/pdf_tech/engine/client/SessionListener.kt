package com.pdftech.pdf_tech.engine.client

import android.os.Parcel
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * L'écouteur d'une session, côté appli (D-062, B2) : comment son ouverture a fini ([opening]), l'état de la session
 * ([state]), puis l'accusé de sa libération ([released]). C'est aussi le jeton du client : `:pdf` voit sa mort, et
 * ferme la session.
 *
 * L'ouverture finit une fois : par `:pdf` (`opened`, `notOpened`), ou par son arrêt, que le client constate
 * ([engineStopped]) ; la première compte. Une session ouverte quand l'ouverture avait déjà fini autrement se ferme
 * aussitôt : personne ne la tiendrait.
 */
internal class SessionListener(private val link: EngineConnection) : ISessionListener.Stub() {
    val opening = CompletableDeferred<SessionOpening>()

    /** Vrai dès qu'une fin de l'ouverture est prise, un peu avant que [opening] la dise. */
    private val answered = AtomicBoolean(false)

    /**
     * L'état de la session, tenu ici dès l'ouverture, que la `ClientSession` prend pour le sien : l'issue de l'analyse,
     * `Analysed` ou `RenderOnly` (B.4, point 9), arrive souvent avant qu'elle existe. Cette issue ne passe que depuis
     * `Analysing`, une fois : jamais sur `Closing` ni sur `Ended`.
     */
    val state = MutableStateFlow<SessionState>(SessionState.Analysing)
    val released = CompletableDeferred<Unit>()

    /**
     * La perte que `:pdf` a dite de cette session, la première : son tas épuisé par elle ([exhausted]), l'original
     * changé ([originalChanged]), ou, en réponse à un rendu, son calque refusé ([RenderResult.OverlayRefused]). Rangée ici
     * avant ce qui finit la session, sa libération ou la mort de `:pdf`, dont elle est la raison (C.1, points 3 et 4) : la
     * `ClientSession`, qui n'existe peut-être pas encore, la lit d'abord ([loss]).
     */
    val lost = CompletableDeferred<SessionLoss>()

    /** [lost], si `:pdf` l'a dite ; nulle sinon. */
    // ExperimentalCoroutinesApi : `getCompleted`, lu une fois la perte rangée.
    @OptIn(ExperimentalCoroutinesApi::class)
    val loss: SessionLoss? get() = if (lost.isCompleted) lost.getCompleted() else null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun opened(session: ISession, pages: Int, firstPage: PageSize, hidesRevisions: Boolean) {
        val opened = SessionOpening.Opened(session, pages, firstPage, hidesRevisions)
        if (answered.compareAndSet(false, true)) opening.complete(opened) else opened.discard()
    }

    override fun notOpened(result: JobResult) {
        // Prise d'abord : l'arrêt qui suit finirait l'ouverture en `EngineStopped` ([engineStopped], sur un autre fil), et
        // l'appli rejouerait un fichier refusé.
        val isFirst = answered.compareAndSet(false, true)
        // À la réception, comme pour une tâche : le client arrête un `:pdf` épuisé, ou dont PdfRenderer est perdu, même
        // pour une ouverture qu'il a abandonnée (§3, B6).
        if (result.end.exhaustsEngine) link.stop(StopCause.Exhausted)
        if (result.spoilsRenderer) link.stop(StopCause.RendererSpoiled)
        // Dite ensuite : l'appli délie `:pdf` dès qu'elle l'apprend, et un lien délié ne l'arrête plus. Android garderait en
        // cache un processus perdu, où chaque ouverture suivante échouerait (vu sous Android 8 ; D-063, A3).
        if (isFirst) opening.complete(SessionOpening.NotOpened(result.end))
    }

    override fun analysed() = analysisEnded(SessionState.Analysed)

    override fun renderOnly(reason: Int) = analysisEnded(SessionState.RenderOnly(renderOnlyReasonOf(reason)))

    private fun analysisEnded(outcome: SessionState) {
        state.compareAndSet(SessionState.Analysing, outcome)
    }

    /**
     * Le tas de `:pdf` épuisé pendant l'analyse (B.4, point 10) ou une tâche (D.2.3) : le client l'arrête, et ses sessions
     * finissent.
     */
    override fun exhausted() {
        lost.complete(SessionLoss.OutOfMemory)
        link.stop(StopCause.Exhausted)
    }

    /** L'original a changé (C.1, point 4) : `:pdf` vit, et libère cette seule session. */
    override fun originalChanged() {
        lost.complete(SessionLoss.OriginalChanged)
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
        if (!answered.compareAndSet(false, true)) return
        val end = if (blamed()) JobEnd.Refused(listOf(Refusal.Unreadable)) else JobEnd.Failed(Failure.EngineStopped)
        opening.complete(SessionOpening.NotOpened(end))
    }
}

/** Comment l'ouverture d'une session a fini, vue du client. */
internal sealed interface SessionOpening {
    /**
     * Ouverte dans `:pdf`, servie par [remote] ; le nombre de pages et la taille de la première sont de PdfRenderer ;
     * [hidesRevisions], ce que dit `Session.hidesRevisions` (D-062, B.5).
     */
    class Opened(val remote: ISession, val pages: Int, val firstPage: PageSize, val hidesRevisions: Boolean) : SessionOpening {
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
