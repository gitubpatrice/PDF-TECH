package com.pdftech.pdf_tech.data.outputs

import java.io.File
import java.io.OutputStream

/**
 * Une destination, le temps d'une publication : ce qu'elle sait créer. La règle « tout ou rien » est à [OutputPublisher],
 * une fois pour toutes. Tout y bloque, sur le dispatcher des entrées et sorties. Fermée, la publication est finie, ou
 * retirée : elle rend ce qu'elle tenait.
 */
internal interface PublishTarget : AutoCloseable {
    /** Une sortie de plus, nommée [name] si le nom est libre : rien ne se voit encore, ou un document vide. */
    fun create(name: String, mimeType: String): Draft

    override fun close() = Unit
}

/** Une sortie en cours de publication. */
internal interface Draft {
    /** Le nom demandé, pour la nommer si elle ne se retire pas. */
    val name: String

    /** Y écrit [source] en entier, jusqu'au disque ; [checkpoint] est appelé à chaque morceau, et lève pour arrêter. */
    fun write(source: File, checkpoint: () -> Unit)

    /** La rend visible sous un nom libre. */
    fun finish(): PublishedFile

    /** La retire, finie ou non ; faux si elle est encore là. */
    fun remove(): Boolean
}

private const val CHUNK_BYTES = 64 * 1024

/** Copie ce fichier dans [target], morceau par morceau, [seen] recevant chacun ; [checkpoint] entre deux. */
internal fun File.copyInto(target: OutputStream, checkpoint: () -> Unit, seen: (ByteArray, Int) -> Unit = { _, _ -> }) {
    val buffer = ByteArray(CHUNK_BYTES)
    inputStream().use { source ->
        while (true) {
            checkpoint()
            val count = source.read(buffer)
            if (count < 0) return
            target.write(buffer, 0, count)
            seen(buffer, count)
        }
    }
}
