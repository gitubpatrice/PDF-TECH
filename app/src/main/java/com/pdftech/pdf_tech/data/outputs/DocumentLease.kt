package com.pdftech.pdf_tech.data.outputs

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri

/**
 * Un document choisi, tenu le temps d'une publication : l'appli n'y fait rien d'autre ([DocumentClaims]), et sa permission
 * devient durable. Sans elle, l'appli relancée après une mort ne pourrait plus rien y retirer, ni y remettre. Rendue à la
 * fin, sauf si l'appli l'avait déjà. Au mieux : un fournisseur peut ne pas la donner.
 */
internal class DocumentLease private constructor(private val giveBack: () -> Unit) : AutoCloseable {
    override fun close() = giveBack()

    companion object {
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Lève [DocumentInUseException] si l'appli tient déjà [document]. */
        fun take(resolver: ContentResolver, claims: DocumentClaims, document: Uri): DocumentLease {
            if (!claims.take(document)) throw DocumentInUseException()
            val held = resolver.persistedUriPermissions.any { it.uri == document }
            val taken = !held && attempt { resolver.takePersistableUriPermission(document, ACCESS) }
            return DocumentLease {
                if (taken) releasePermission(resolver, document)
                claims.release(document)
            }
        }

        /** Rend la permission qu'une vie précédente a prise sur [document], sauf si une publication d'ici le tient. */
        fun giveBack(resolver: ContentResolver, claims: DocumentClaims, document: Uri) {
            if (!claims.take(document)) return
            releasePermission(resolver, document)
            claims.release(document)
        }

        /**
         * Rend toutes celles que rien ne tient : prises juste avant une mort, aucun journal ne les nomme, et leur nombre est
         * compté. Les documents récents, quand l'appli en aura, seront à épargner ici.
         */
        fun giveBackForgotten(resolver: ContentResolver, claims: DocumentClaims) =
            resolver.persistedUriPermissions.forEach { giveBack(resolver, claims, it.uri) }

        private fun releasePermission(resolver: ContentResolver, document: Uri) {
            attempt { resolver.releasePersistableUriPermission(document, ACCESS) }
        }

        private fun attempt(call: () -> Unit): Boolean = try {
            call()
            true
        } catch (expected: SecurityException) {
            false
        }
    }
}
