package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.write.Workspace
import com.tom_roush.pdfbox.cos.COSDictionary

/**
 * Ce que fait une tâche de session ([SessionTasks]), pas à pas : [next] lit au plus une page du document analysé, sous le
 * point d'annulation donné, et rend un morceau du résultat, ou la fin. Entre deux pas, une autre tâche avance.
 */
internal fun interface SessionWork {
    fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep

    companion object {
        /** Le travail que [demand] demande, sous [limits] ; [overlays], ce que la session sait des calques de ses pages. */
        fun of(demand: SessionDemand, limits: SessionLimits, overlays: PageOverlays): SessionWork = when (demand) {
            is SessionDemand.Text -> TextWork(demand.page, limits.pageCharacters)
            is SessionDemand.Search -> SearchWork(demand, limits.pageCharacters)
            is SessionDemand.Overlay -> OverlayWork(demand.page, limits.overlay, overlays)
        }
    }
}

/** Ce que rend un pas d'une tâche de session. */
internal sealed interface SessionStep {
    class Partial(val part: SessionPart) : SessionStep

    class Ended(val end: SessionTaskEnd) : SessionStep
}

/**
 * La fin d'une tâche de session que [end] a fait finir avant son terme : le disque plein se dit, que l'utilisateur peut lever ;
 * annulée, c'est la session qui s'en va (l'annulation du client, [SessionTasks] la dit), comme un processus qui s'arrête ;
 * toute autre est une erreur du moteur.
 */
internal fun sessionTaskEndOf(end: JobEnd): SessionTaskEnd = when {
    end == JobEnd.Cancelled || end.exhaustsEngine -> SessionTaskEnd.Unavailable
    end == JobEnd.Failed(Failure.StorageFull) -> SessionTaskEnd.Failed(Failure.StorageFull)
    else -> SessionTaskEnd.Failed(Failure.Internal)
}

/**
 * Le document qu'une session analysée tient ouvert, lu de [file], les places de ses pages, relevées à la première, et l'espace
 * où la session écrit ([workspace]).
 */
internal class AnalysedDocument(
    val opened: OpenedDocument,
    private val file: SessionInput.Readable,
    val workspace: Workspace,
) : AutoCloseable {
    private var slots: List<COSDictionary>? = null

    /** L'original n'est plus celui de l'ouverture (D-062, C.1, point 4). */
    val hasChanged: Boolean get() = file.hasChanged

    /** Ses pages, au rang de PdfRenderer : l'analyse a relié les deux (B.4, point 8). */
    fun pages(checkpoint: () -> Unit): List<COSDictionary> =
        slots ?: PageTree.of(opened.document.documentCatalog.cosObject, checkpoint).slots.also { slots = it }

    override fun close() = opened.close()
}
