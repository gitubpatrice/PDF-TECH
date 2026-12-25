package com.pdftech.pdf_tech.engine.client

import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.SearchEvent
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.contract.TextMatch
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Une [Session] côté appli (D-062, B) : le binder de la session dans `:pdf`, son état, ses rendus, l'un après l'autre
 * et sous leur échéance ([calls], B7), le texte de ses pages, une page à la fois (D.2.3), et ses recherches, l'une après
 * l'autre (D.3). Elle est un usager de `:pdf` ([use]) jusqu'à sa fin.
 *
 * Son état est celui que tient l'écouteur ([SessionListener.state]) : l'issue de l'analyse y est déjà si elle est
 * arrivée avant elle (B.4, point 9). Sa fin vient de `:pdf` : l'accusé de sa libération qui suit [close]
 * ([SessionListener.released]), attendu à temps (B.4, point 6), ou sa mort ([link]) ; la première compte. Une perte que
 * `:pdf` a dite ([SessionListener.lost]) la ferme, et en reste la raison, de quelque façon qu'elle finisse. Sinon, une
 * mort que personne n'a demandée, ou une échéance passée, pendant que PdfRenderer rendait l'une de ses pages, lui est
 * imputée ([mark]).
 */
internal class ClientSession(
    opened: SessionOpening.Opened,
    private val link: EngineConnection,
    private val listener: SessionListener,
    private val mark: RenderMark,
    private val calls: SessionCalls,
    private val use: AutoCloseable,
) : Session {
    private val remote = opened.remote
    private val current = listener.state
    private val renders = Mutex()
    private val texts = Mutex()
    private val searches = Mutex()
    private val ending = AtomicBoolean(false)

    @Volatile
    private var engineWatch: DisposableHandle? = null

    override val pages: Int = opened.pages

    override val firstPage: PageSize = opened.firstPage

    override val hidesRevisions: Boolean = opened.hidesRevisions

    override val state: StateFlow<SessionState> = current.asStateFlow()

    init {
        listener.released.invokeOnCompletion { end { listener.loss } }
        val watch = link.whenStopped { cause -> end { lossAt(cause) } }
        engineWatch = watch
        // `:pdf` arrêté pendant que la surveillance se posait : [end] n'a peut-être pas pu la retirer.
        if (ending.get()) watch.dispose()
        // Perdue sans que `:pdf` s'arrête, sa libération s'attend comme celle d'une session fermée : une analyse sourde la
        // garderait sinon sans fin (C.1, point 4).
        listener.lost.invokeOnCompletion { close() }
    }

    override suspend fun render(page: Int, frame: PageFrame): Rendering {
        requirePage(page)
        return renders.withLock {
            if (!current.value.isOpen) Rendering.Ended else calls.call(link, ::discard) { rendered(page, frame) }
        }
    }

    override suspend fun text(page: Int): PageText {
        requirePage(page)
        return texts.withLock {
            val words = mutableListOf<PageWord>()
            val end = calls.task(link, remote, SessionDemand.Text(page)) { part -> words += (part as SessionPart.Words).words }
            when (end) {
                is SessionTaskEnd.TextRead -> PageText.Read(words, end.isComplete)
                is SessionTaskEnd.Failed -> PageText.Failed(end.failure)
                // Annulée, une tâche ne répond qu'à un client qui ne l'attend plus.
                SessionTaskEnd.Unavailable, SessionTaskEnd.Cancelled -> PageText.Unavailable
                is SessionTaskEnd.Searched -> error("la fin d'une recherche pour un texte")
            }
        }
    }

    override fun search(query: String, from: Int): Flow<SearchEvent> {
        requirePage(from)
        require(query.length <= Session.MAX_QUERY) { "une demande de ${query.length} caractères" }
        return flow {
            val end = searches.withLock {
                val matches = mutableListOf<TextMatch>()
                calls.task(link, remote, SessionDemand.Search(query, from)) { part ->
                    part as SessionPart.Matches
                    matches += part.matches
                    if (part.endsPage) {
                        emit(SearchEvent.PageSearched(part.page, matches.toList(), part.isComplete))
                        matches.clear()
                    }
                }
            }
            // Hors du verrou : qui apprend cette fin peut lancer la recherche suivante.
            emit(searchEndOf(end))
        }
    }

    /** Ferme la session ; sa fin doit venir dans [Frontier.RELEASE_MILLIS], sinon `:pdf` est arrêté (B.4, point 6). */
    override fun close() {
        if (!moveTo(SessionState.Closing) { it.isOpen }) return
        remote.closeQuietly()
        calls.closed(link) { current.first { it is SessionState.Ended } }
    }

    /** Le rendu par `:pdf`, un appel Binder qui attend l'image. */
    private fun rendered(page: Int, frame: PageFrame): Rendering = try {
        when (val result = remote.render(page, frame)?.result) {
            is RenderResult.Rendered -> Rendering.Rendered(result.image, result.page)
            // Une réponse vide : une exception de `:pdf` que rien n'y a traduite ne traverse pas le Binder.
            null, RenderResult.PageUnrenderable -> Rendering.PageUnrenderable
            // Fermée pendant que le rendu attendait son tour : son état le dira.
            RenderResult.Ended -> Rendering.Ended
            // Le tas de `:pdf` épuisé par ce rendu : l'arrêt finit toutes ses sessions, sans en accuser aucune (C.2).
            RenderResult.Exhausted -> Rendering.Ended.also { link.stop(StopCause.Exhausted) }
            // Les rendus d'une session passent l'un après l'autre ([renders]) : un second en vol est une erreur du moteur.
            RenderResult.Busy -> error("deux rendus en vol pour une session")
        }
    } catch (expected: RemoteException) {
        // `:pdf` est mort, parfois arrêté à l'échéance de ce rendu : son arrêt finit la session.
        Rendering.Ended
    }

    /**
     * Ce que la mort de `:pdf`, arrêté pour [cause], fait perdre à la session : la perte qu'il a dite, d'abord (C.1,
     * points 3 et 4) ; sinon sa page, si elle lui est imputée (B.3).
     */
    private fun lossAt(cause: StopCause?): SessionLoss =
        listener.loss ?: mark.blamedFor(cause)?.let(SessionLoss::PageStopped) ?: SessionLoss.EngineStopped

    /**
     * La session a fini, par sa libération ou par la mort de `:pdf` : elle cesse d'être un usager de `:pdf`,
     * PUIS son état le dit. Qui voit la fin trouve donc `:pdf` délié si elle en était le dernier usager : sous Android 8
     * à 10, un lien neuf lié avant cette déliaison attendrait en vain ([EngineProcess] ; vu en CI). [loss] ne se lit
     * qu'une fois : une perte peut lire sa marque.
     */
    private fun end(loss: () -> SessionLoss?) {
        if (!ending.compareAndSet(false, true)) return
        val ended = SessionState.Ended(loss())
        engineWatch?.dispose()
        use.close()
        current.value = ended
    }

    /** Passe à [next] si l'état courant le permet ([from]) ; faux sinon. */
    private fun moveTo(next: SessionState, from: (SessionState) -> Boolean): Boolean {
        var moved = false
        current.update { now ->
            moved = from(now)
            if (moved) next else now
        }
        return moved
    }

    private fun requirePage(page: Int) =
        require(page in 0 until pages) { "page $page hors des $pages pages du document" }

    private val SessionState.isOpen: Boolean get() = this !is SessionState.Closing && this !is SessionState.Ended

    /** Une image arrivée pour une coroutine annulée : personne ne la recyclera. */
    private fun discard(rendering: Rendering) {
        if (rendering is Rendering.Rendered) rendering.image.recycle()
    }
}

/** Le dernier événement d'une recherche que [end] a finie. */
private fun searchEndOf(end: SessionTaskEnd): SearchEvent = when (end) {
    is SessionTaskEnd.Searched -> SearchEvent.Finished(end.isTruncated)
    is SessionTaskEnd.Failed -> SearchEvent.Failed(end.failure)
    // Annulée, une tâche ne répond qu'à un client qui ne l'attend plus.
    SessionTaskEnd.Unavailable, SessionTaskEnd.Cancelled -> SearchEvent.Unavailable
    is SessionTaskEnd.TextRead -> error("la fin d'un texte pour une recherche")
}
