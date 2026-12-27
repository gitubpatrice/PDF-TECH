package com.pdftech.pdf_tech.data.outputs

import android.os.CancellationSignal
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.FingerprintDigest
import java.io.File
import java.io.InputStream
import java.io.OutputStream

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

private const val CHUNK_BYTES = 64 * 1024

/** Lit ce flux jusqu'au bout, [seen] recevant chaque morceau ; [cancellation] se lit avant chacun. */
internal fun InputStream.forEachChunk(cancellation: CancellationSignal?, seen: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(CHUNK_BYTES)
    while (true) {
        cancellation?.throwIfCanceled()
        val count = read(buffer)
        if (count < 0) return
        seen(buffer, count)
    }
}

/** Copie ce fichier dans [target], morceau par morceau, [seen] recevant chacun. */
internal fun File.copyInto(
    target: OutputStream,
    cancellation: CancellationSignal?,
    seen: (ByteArray, Int) -> Unit = { _, _ -> },
) = inputStream().use { source ->
    source.forEachChunk(cancellation) { bytes, count ->
        target.write(bytes, 0, count)
        seen(bytes, count)
    }
}

/** L'empreinte de ce fichier. */
internal fun File.fingerprint(cancellation: CancellationSignal? = null): FileFingerprint {
    val digest = FingerprintDigest()
    inputStream().use { it.forEachChunk(cancellation, digest::update) }
    return digest.finish()
}
