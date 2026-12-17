package com.pdftech.pdf_tech.engine.client

import android.os.RemoteException
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Une [Session] côté appli (D-062, B) : le binder de la session dans `:pdf`, son état, et ses rendus, l'un après
 * l'autre (B7). Elle est un usager de `:pdf` ([use]) jusqu'à sa fin.
 *
 * Sa fin vient de `:pdf` : l'accusé de sa libération qui suit [close] ([SessionListener.released]), ou sa mort ([link]) ;
 * la première compte. Une mort que personne n'a demandée, pendant que PdfRenderer rendait l'une de ses pages, lui est
 * imputée ([mark]).
 */
internal class ClientSession(
    opened: SessionOpening.Opened,
    link: EngineConnection,
    listener: SessionListener,
    private val mark: RenderMark,
    private val io: CoroutineDispatcher,
    private val use: AutoCloseable,
) : Session {
    private val remote = opened.remote
    private val current = MutableStateFlow<SessionState>(SessionState.Analysing)
    private val renders = Mutex()

    @Volatile
    private var engineWatch: DisposableHandle? = null

    override val pages: Int = opened.pages

    override val firstPage: PageSize = opened.firstPage

    override val state: StateFlow<SessionState> = current.asStateFlow()

    init {
        listener.released.invokeOnCompletion { end { null } }
        val watch = link.whenStopped { cause -> end { lossAt(cause) } }
        engineWatch = watch
        // `:pdf` arrêté avant que la surveillance soit gardée : [end] n'a pas pu la retirer.
        if (current.value is SessionState.Ended) watch.dispose()
    }

    override suspend fun render(page: Int, frame: PageFrame): Rendering {
        require(page in 0 until pages) { "page $page hors des $pages pages du document" }
        return renders.withLock {
            if (!current.value.isOpen) Rendering.Ended else withContextOrDiscard(io, ::discard) { rendered(page, frame) }
        }
    }

    override fun close() {
        if (moveTo(SessionState.Closing) { it.isOpen }) remote.closeQuietly()
    }

    /** Le rendu par `:pdf`, un appel Binder qui attend l'image. */
    private fun rendered(page: Int, frame: PageFrame): Rendering = try {
        when (val result = remote.render(page, frame)?.result) {
            is RenderResult.Rendered -> Rendering.Rendered(result.image, result.page)
            // Une réponse vide : l'image n'a pas pu s'écrire dans la réponse (`Bitmap.writeToParcel` lève quand la
            // mémoire partagée manque ; son exception ne traverse pas, et le Binder rend une réponse vide). Comme un
            // manque de mémoire au rendu, jusqu'à la partie C (C1, C4).
            null, RenderResult.PageUnrenderable -> Rendering.PageUnrenderable
            // Fermée pendant que le rendu attendait son tour : son état le dira.
            RenderResult.Ended -> Rendering.Ended
            // Les rendus d'une session passent l'un après l'autre ([renders]) : un second en vol est une erreur du moteur.
            RenderResult.Busy -> error("deux rendus en vol pour une session")
        }
    } catch (expected: RemoteException) {
        // `:pdf` est mort : son arrêt finit la session.
        Rendering.Ended
    }

    /** Ce que la mort de `:pdf`, arrêté pour [cause], fait perdre à la session (B.3) : sa page, si elle lui est imputée. */
    private fun lossAt(cause: StopCause?): SessionLoss =
        mark.blamedFor(cause)?.let(SessionLoss::PageStopped) ?: SessionLoss.EngineStopped

    /**
     * La session a fini, par sa libération (une perte nulle) ou par une perte : elle n'est plus un usager de `:pdf`.
     * [loss] ne se lit que si elle n'avait pas déjà fini : une perte peut lire sa marque.
     */
    private fun end(loss: () -> SessionLoss?) {
        if (current.value is SessionState.Ended || !moveTo(SessionState.Ended(loss())) { it !is SessionState.Ended }) return
        engineWatch?.dispose()
        use.close()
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

    private val SessionState.isOpen: Boolean get() = this !is SessionState.Closing && this !is SessionState.Ended

    /** Une image arrivée pour une coroutine annulée : personne ne la recyclera. */
    private fun discard(rendering: Rendering) {
        if (rendering is Rendering.Rendered) rendering.image.recycle()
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
