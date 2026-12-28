package com.pdftech.pdf_tech.data.outputs

import android.net.Uri

/**
 * Un document choisi, tenu le temps d'une publication : l'appli n'y fait rien d'autre ([DocumentClaims]), et sa permission
 * devient durable. Sans elle, l'appli relancée après une mort ne pourrait plus rien y retirer, ni y remettre.
 */
internal class DocumentLease private constructor(
    private val claims: DocumentClaims,
    private val document: Uri,
) : AutoCloseable {
    override fun close() {
        claims.access.letGo(document)
        claims.release(document)
    }

    companion object {
        /** Lève [DocumentInUseException] si l'appli tient déjà [document]. */
        fun take(claims: DocumentClaims, document: Uri): DocumentLease {
            if (!claims.take(document)) throw DocumentInUseException()
            claims.access.hold(document)
            return DocumentLease(claims, document)
        }
    }
}
