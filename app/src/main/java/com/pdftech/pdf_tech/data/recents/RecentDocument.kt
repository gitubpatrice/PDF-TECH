package com.pdftech.pdf_tech.data.recents

import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import java.time.Instant

/** Un document ouvert récemment, et la page où l'on en était. */
data class RecentDocument(
    val ref: DocumentRef,

    /** Ce que son fournisseur en disait quand il s'est ouvert. */
    val info: DocumentInfo,
    val openedAt: Instant,
    val isFavorite: Boolean = false,

    /** Numérotée à partir de 0. */
    val page: Int = 0,
)

/** Au-delà, les plus anciens s'oublient, sauf les favoris : la 1.x les évinçait comme les autres. */
internal const val MAX_RECENTS = 50

/** Au-delà, un favori de plus se refuse. Les deux limites tiennent loin des 128 permissions d'Android 8 à 10 (D-066, C6). */
const val MAX_FAVORITES = 50

/** Ces récents, et ceux de [older] qui n'y sont pas : ce qui est déjà là gagne (D-065, B4). */
internal fun List<RecentDocument>.completedBy(older: List<RecentDocument>): List<RecentDocument> =
    (this + older).distinctBy(RecentDocument::ref).sortedByDescending(RecentDocument::openedAt).capped()

/** Le document [from] est maintenant [to] ; s'il y était déjà, il n'y est toujours qu'une fois. */
internal fun List<RecentDocument>.moved(from: DocumentRef, to: DocumentRef): List<RecentDocument> =
    map { if (it.ref == from) it.copy(ref = to) else it }.distinctBy(RecentDocument::ref)

/** [ref] s'est ouvert à l'instant [at] ; il garde son favori, sa page, et ce que [info] ne dit plus de lui. */
internal fun List<RecentDocument>.opened(ref: DocumentRef, info: DocumentInfo, at: Instant): List<RecentDocument> {
    val known = find { it.ref == ref }
    val opened = known?.copy(info = info.completedBy(known.info), openedAt = at) ?: RecentDocument(ref, info, at)
    return listOf(opened).completedBy(this)
}

/** [ref] devient un favori, ou cesse de l'être ; nul si les favoris sont au complet. */
internal fun List<RecentDocument>.favored(ref: DocumentRef, isFavorite: Boolean): List<RecentDocument>? {
    val others = count { it.isFavorite && it.ref != ref }
    if (isFavorite && others >= MAX_FAVORITES) return null
    return map { if (it.ref == ref) it.copy(isFavorite = isFavorite) else it }.capped()
}

private fun DocumentInfo.completedBy(older: DocumentInfo) = DocumentInfo(name ?: older.name, size ?: older.size)

private fun List<RecentDocument>.capped(): List<RecentDocument> {
    var room = MAX_RECENTS
    return filter { it.isFavorite || room-- > 0 }
}
