package com.pdftech.pdf_tech.data.recents

import com.pdftech.pdf_tech.data.files.DocumentRef
import java.time.Instant

/** Un document ouvert récemment, et la page où l'on en était. */
data class RecentDocument(
    val ref: DocumentRef,
    val name: String,
    val sizeBytes: Long,
    val openedAt: Instant,
    val isFavorite: Boolean = false,

    /** Numérotée à partir de 0. */
    val page: Int = 0,
)

/** Au-delà, les plus anciens s'oublient, sauf les favoris : la 1.x les évinçait comme les autres. */
internal const val MAX_RECENTS = 50

/** Ces récents, et ceux de [older] qui n'y sont pas : ce qui est déjà là gagne (D-065, B4). */
internal fun List<RecentDocument>.completedBy(older: List<RecentDocument>): List<RecentDocument> =
    (this + older).distinctBy(RecentDocument::ref).sortedByDescending(RecentDocument::openedAt).capped()

/** Le document [from] est maintenant [to] ; s'il y était déjà, il n'y est toujours qu'une fois. */
internal fun List<RecentDocument>.moved(from: DocumentRef, to: DocumentRef): List<RecentDocument> =
    map { if (it.ref == from) it.copy(ref = to) else it }.distinctBy(RecentDocument::ref)

private fun List<RecentDocument>.capped(): List<RecentDocument> {
    // Même avec cinquante favoris, le document qu'on vient d'ouvrir se montre.
    var room = (MAX_RECENTS - count(RecentDocument::isFavorite)).coerceAtLeast(1)
    return filter { it.isFavorite || room-- > 0 }
}
