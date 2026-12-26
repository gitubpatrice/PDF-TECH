package com.pdftech.pdf_tech.engine.client

import com.pdftech.pdf_tech.engine.contract.PageOverlay
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.SearchEvent
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.TextMatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Ce qu'une session lit de son document analysé, côté appli : le texte de ses pages, une page à la fois (D-062, D.2.3), ses
 * recherches, l'une après l'autre (D.3), et les calques de ses pages, de même (D.4.3). Chacune est une tâche de [remote], par
 * [calls] ; la [ClientSession] a vérifié la page.
 */
internal class SessionReads(private val link: EngineConnection, private val remote: ISession, private val calls: SessionCalls) {
    private val texts = Mutex()
    private val searches = Mutex()
    private val overlays = Mutex()

    suspend fun text(page: Int): PageText = texts.withLock {
        val words = mutableListOf<PageWord>()
        val end = calls.task(link, remote, SessionDemand.Text(page)) { part -> words += (part as SessionPart.Words).words }
        when (end) {
            is SessionTaskEnd.TextRead -> PageText.Read(words, end.isComplete)
            is SessionTaskEnd.Failed -> PageText.Failed(end.failure)
            // Annulée, une tâche ne répond qu'à un client qui ne l'attend plus.
            SessionTaskEnd.Unavailable, SessionTaskEnd.Cancelled -> PageText.Unavailable
            is SessionTaskEnd.Searched, is SessionTaskEnd.Overlaid -> anotherTaskEnded(end)
        }
    }

    suspend fun overlay(page: Int): PageOverlay {
        val end = overlays.withLock {
            calls.task(link, remote, SessionDemand.Overlay(page)) { part -> error("un morceau pour un calque : $part") }
        }
        return when (end) {
            is SessionTaskEnd.Overlaid -> when (end.overlay) {
                KnownOverlay.READY -> PageOverlay.Ready
                KnownOverlay.NOTHING -> PageOverlay.Nothing
                KnownOverlay.NOT_DRAWABLE -> PageOverlay.NotDrawable
            }
            is SessionTaskEnd.Failed -> PageOverlay.Failed(end.failure)
            SessionTaskEnd.Unavailable, SessionTaskEnd.Cancelled -> PageOverlay.Unavailable
            is SessionTaskEnd.TextRead, is SessionTaskEnd.Searched -> anotherTaskEnded(end)
        }
    }

    fun search(query: String, from: Int): Flow<SearchEvent> {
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

    /** Le dernier événement d'une recherche que [end] a finie. */
    private fun searchEndOf(end: SessionTaskEnd): SearchEvent = when (end) {
        is SessionTaskEnd.Searched -> SearchEvent.Finished(end.isTruncated)
        is SessionTaskEnd.Failed -> SearchEvent.Failed(end.failure)
        SessionTaskEnd.Unavailable, SessionTaskEnd.Cancelled -> SearchEvent.Unavailable
        is SessionTaskEnd.TextRead, is SessionTaskEnd.Overlaid -> anotherTaskEnded(end)
    }

    private fun anotherTaskEnded(end: SessionTaskEnd): Nothing = error("la fin d'une autre tâche : $end")
}
