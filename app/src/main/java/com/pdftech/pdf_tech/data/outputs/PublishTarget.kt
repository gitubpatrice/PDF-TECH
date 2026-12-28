package com.pdftech.pdf_tech.data.outputs

import java.io.File

/**
 * Une destination, le temps d'une publication : ce qu'elle sait créer. La règle « tout ou rien » est à [OutputPublisher],
 * une fois pour toutes. Tout y bloque, sur le dispatcher des entrées et sorties. Fermée, la publication est finie, ou
 * retirée : elle rend ce qu'elle tenait.
 */
internal interface PublishTarget : AutoCloseable {
    /** Vrai si elle remplace un document : le retirer, c'est alors le remettre comme il était. */
    val replaces: Boolean get() = false

    /** Une sortie de plus, nommée [name] si le nom est libre : rien ne se voit encore, ou un document vide. */
    fun create(name: String, mimeType: String): Draft

    override fun close() = Unit
}

/** Une sortie en cours de publication. */
internal interface Draft {
    /** Le nom demandé, pour la nommer si elle ne se retire pas. */
    val name: String

    /** Y écrit [source] en entier, jusqu'au disque ; lève au plus tard un morceau après l'annulation de la publication. */
    fun write(source: File)

    /** La rend visible sous un nom libre. */
    fun finish(): PublishedFile

    /** La retire, finie ou non ; faux si elle est encore là. */
    fun remove(): Boolean
}
