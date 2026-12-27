package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.os.CancellationSignal
import java.io.File

/**
 * Le document que le sélecteur a rendu existe et n'est pas vide : l'utilisateur a répondu « remplacer » (D-063, E4 bis et
 * E8). Écrire, ici, c'est préparer : la copie de secours et son journal, l'original intact. Finir, c'est l'écrire, puis le
 * relire, sans plus pouvoir s'annuler : un remplacement commencé va au bout, ou se remet.
 *
 * La remise elle-même manquée, la copie reste, et [suspended] reçoit le remplacement, que l'accueil montrera.
 */
internal class ReplacementTarget(
    private val lease: DocumentLease,
    private val documents: ChosenDocuments,
    private val document: Uri,
    private val folder: File,
    private val cancellation: CancellationSignal,
    private val suspended: (Replacement) -> Unit,
) : PublishTarget {
    override val replaces = true

    /** Celui dont l'original attend d'être remis. */
    private var waiting: Replacement? = null

    override fun create(name: String, mimeType: String): Draft = Replaced(name)

    /** Ni la permission ni le document ne se rendent tant que l'original n'est pas remis. */
    override fun close() {
        waiting?.let(suspended) ?: lease.close()
    }

    private inner class Replaced(asked: String) : Draft {
        private val replacement = Replacement.create(folder)
        private var output: File? = null

        override var name = asked
            private set

        override fun write(source: File) {
            name = documents.nameOf(document, cancellation) ?: name
            val original = documents.copyTo(document, replacement.copy, cancellation)
            replacement.prepared(document, name, original, source.fingerprint(cancellation))
            output = source
        }

        override fun finish(): PublishedFile {
            val source = checkNotNull(output) { "finir avant d'écrire" }
            replacement.touched()
            waiting = replacement
            documents.overwrite(document, source)
            // Relu, il est fini : plus rien ne doit pouvoir le défaire, pas même un journal qui ne s'écrirait plus.
            forget()
            return PublishedFile(document, name)
        }

        /** Remet l'original s'il a pu être touché ; ce qui l'en empêche se lève, et [waiting] le garde. */
        override fun remove(): Boolean {
            if (waiting != null) replacement.restore(documents)
            forget()
            return true
        }

        private fun forget() {
            waiting = null
            replacement.forget()
        }
    }
}
