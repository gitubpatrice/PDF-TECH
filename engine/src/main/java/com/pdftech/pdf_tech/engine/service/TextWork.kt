package com.pdftech.pdf_tech.engine.service

import android.os.Parcel
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.text.FoldedPage
import com.pdftech.pdf_tech.engine.text.PageReading
import com.pdftech.pdf_tech.engine.text.PageWords

/** Les mots de la page de rang [page], de [pageCharacters] caractères au plus : lus au premier pas, un morceau par pas. */
internal class TextWork(private val page: Int, private val pageCharacters: Int) : SessionWork {
    private var parts: Iterator<SessionPart>? = null
    private var isComplete = false

    override fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep {
        val left = parts ?: read(document, checkpoint).also { parts = it }
        return if (left.hasNext()) SessionStep.Partial(left.next()) else SessionStep.Ended(SessionTaskEnd.TextRead(isComplete))
    }

    private fun read(document: AnalysedDocument, checkpoint: () -> Unit): Iterator<SessionPart> {
        val reading = document.read(page, pageCharacters, checkpoint)
        isComplete = reading.isComplete
        return splitIntoParts(reading.words, SessionPart::Words).map(SessionPart::Words).iterator()
    }
}

/**
 * La recherche [demand] (D-062, D.3) : elle part de sa page, va jusqu'à la dernière, puis reprend à la première. Un pas lit au
 * plus une page, de [pageCharacters] caractères au plus ; chaque page part en un morceau au moins, même sans occurrence. À la
 * première occurrence au-delà de [MAX_MATCHES], elle s'arrête et le dit.
 */
internal class SearchWork(private val demand: SessionDemand.Search, private val pageCharacters: Int) : SessionWork {
    private val query = FoldedPage.foldedQuery(demand.query)
    private var parts = emptyList<SessionPart>().iterator()
    private var pagesRead = 0
    private var found = 0
    private var isTruncated = false

    override fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep {
        if (!parts.hasNext() && hasMore(document, checkpoint)) parts = search(document, checkpoint)
        return when {
            parts.hasNext() -> SessionStep.Partial(parts.next())
            else -> SessionStep.Ended(SessionTaskEnd.Searched(isTruncated))
        }
    }

    private fun hasMore(document: AnalysedDocument, checkpoint: () -> Unit): Boolean =
        query.isNotEmpty() && !isTruncated && pagesRead < document.pages(checkpoint).size

    private fun search(document: AnalysedDocument, checkpoint: () -> Unit): Iterator<SessionPart> {
        val page = (demand.from + pagesRead++) % document.pages(checkpoint).size
        val reading = document.read(page, pageCharacters, checkpoint)
        val left = MAX_MATCHES - found
        val seen = FoldedPage(reading.placed, checkpoint).matches(query, atMost = left + 1, checkpoint)
        isTruncated = seen.size > left
        val matches = seen.take(left)
        found += matches.size
        val shares = splitIntoParts(matches) { SessionPart.Matches(page, it, reading.isComplete, endsPage = true) }
            .ifEmpty { listOf(emptyList()) }
        return shares.mapIndexed { index, share ->
            SessionPart.Matches(page, share, reading.isComplete, endsPage = index == shares.lastIndex)
        }.iterator()
    }

    companion object {
        /** Bien plus que l'on n'en parcourt ; l'appli les tient toutes, une centaine d'octets par ligne touchée. */
        const val MAX_MATCHES = 10_000
    }
}

/** Ce qui se lit de la page de rang [page] de ce document, [characters] caractères au plus. */
private fun AnalysedDocument.read(page: Int, characters: Int, checkpoint: () -> Unit): PageReading =
    PageWords(opened, characters).of(pages(checkpoint)[page], checkpoint)

/**
 * [items] en parts dont le morceau ([part]) fait [TaskPart.MAX_BYTES] au plus, mesuré comme il s'écrit sur le fil. Une part a
 * un élément au moins : ni un mot, ni une occurrence n'atteint cette borne (`WordBreaker.MAX_WORD`, `FoldedPage.MAX_QUADS`).
 */
internal fun <T> splitIntoParts(items: List<T>, part: (List<T>) -> SessionPart): List<List<T>> {
    val shares = mutableListOf<MutableList<T>>()
    val empty = bytesOf(part(emptyList()))
    var bytes = 0
    items.forEach { item ->
        val more = bytesOf(part(listOf(item))) - empty
        if (shares.isEmpty() || bytes + more > TaskPart.MAX_BYTES) {
            shares += mutableListOf<T>()
            bytes = empty
        }
        shares.last() += item
        bytes += more
    }
    return shares
}

/** La taille sur le fil d'un morceau de [part]. */
private fun bytesOf(part: SessionPart): Int {
    val parcel = Parcel.obtain()
    try {
        TaskPart(part).writeToParcel(parcel, 0)
        return parcel.dataSize()
    } finally {
        parcel.recycle()
    }
}
