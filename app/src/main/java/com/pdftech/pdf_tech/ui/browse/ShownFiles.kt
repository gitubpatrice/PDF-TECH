package com.pdftech.pdf_tech.ui.browse

import com.pdftech.pdf_tech.core.TextSearch
import com.pdftech.pdf_tech.data.browse.FoundDocument
import com.pdftech.pdf_tech.data.browse.FoundFolder
import com.pdftech.pdf_tech.data.browse.Listing
import java.text.Collator
import java.time.Instant

/** L'ordre des documents ; les dossiers, eux, se suivent toujours par leur nom. */
enum class FileOrder { Newest, Name }

/** Ce que l'écran montre d'un lieu : la réponse [listing], réduite à ce que l'utilisateur cherche, dans l'ordre qu'il veut. */
data class ShownFiles(
    val listing: Listing,
    val folders: List<FoundFolder> = emptyList(),
    val documents: List<FoundDocument> = emptyList(),
) {
    val isEmpty: Boolean get() = folders.isEmpty() && documents.isEmpty()
}

/** Long pour des milliers de fichiers : hors du fil principal (D-070, 6). */
internal fun Listing.shown(searched: String, order: FileOrder): ShownFiles {
    if (this !is Listing.Found) return ShownFiles(this)
    val search = TextSearch(searched)
    val named = documents.filter { search.isIn(it.info.name.orEmpty()) }
    return ShownFiles(
        listing = this,
        folders = folders.filter { search.isIn(it.name.orEmpty()) }.sortedByName { it.name.orEmpty() },
        documents = when (order) {
            FileOrder.Newest -> named.sortedByDescending { it.modifiedAt ?: Instant.MIN }
            FileOrder.Name -> named.sortedByName { it.info.name.orEmpty() }
        },
    )
}

/** Dans l'ordre alphabétique de la langue de l'utilisateur ; la clé de chaque nom ne se calcule qu'une fois. */
private fun <T> List<T>.sortedByName(nameOf: (T) -> String): List<T> {
    val collator = Collator.getInstance()
    return map { it to collator.getCollationKey(nameOf(it)) }.sortedBy { (_, key) -> key }.map { (item, _) -> item }
}
