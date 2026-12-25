package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.text.PageWords
import com.pdftech.pdf_tech.engine.text.WordParts
import com.tom_roush.pdfbox.cos.COSDictionary

/**
 * Ce que fait une tâche de session ([SessionTasks]), pas à pas : [next] lit au plus une page du document analysé, sous le
 * point d'annulation donné, et rend un morceau du résultat, ou la fin. Entre deux pas, une autre tâche avance.
 */
internal fun interface SessionWork {
    fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep

    companion object {
        /** Le travail que [demand] demande ; une page y porte [pageCharacters] caractères au plus. */
        fun of(demand: SessionDemand, pageCharacters: Int): SessionWork = when (demand) {
            is SessionDemand.Text -> TextWork(demand.page, pageCharacters)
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

/** Le document qu'une session analysée tient ouvert, lu de [file], et les places de ses pages, relevées à la première. */
internal class AnalysedDocument(val opened: OpenedDocument, private val file: SessionInput.Readable) : AutoCloseable {
    private var slots: List<COSDictionary>? = null

    /** L'original n'est plus celui de l'ouverture (D-062, C.1, point 4). */
    val hasChanged: Boolean get() = file.hasChanged

    /** La page de rang [rank], celui de PdfRenderer : l'analyse a relié les deux (B.4, point 8). */
    fun page(rank: Int, checkpoint: () -> Unit): COSDictionary {
        val known = slots ?: PageTree.of(opened.document.documentCatalog.cosObject, checkpoint).slots.also { slots = it }
        return known[rank]
    }

    override fun close() = opened.close()
}

/** Les mots de la page de rang [page] : lus au premier pas, envoyés un morceau par pas. */
private class TextWork(private val page: Int, private val pageCharacters: Int) : SessionWork {
    private var parts: Iterator<SessionPart>? = null
    private var isComplete = false

    override fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep {
        val left = parts ?: read(document, checkpoint).also { parts = it }
        return if (left.hasNext()) SessionStep.Partial(left.next()) else SessionStep.Ended(SessionTaskEnd.TextRead(isComplete))
    }

    private fun read(document: AnalysedDocument, checkpoint: () -> Unit): Iterator<SessionPart> {
        val reading = PageWords(document.opened, pageCharacters).of(document.page(page, checkpoint), checkpoint)
        isComplete = reading.isComplete
        return WordParts.of(reading.words).iterator()
    }
}
