package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.os.CancellationSignal
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments.Content
import java.io.File

/**
 * « Enregistrer sous… » : le document vide, ou le dossier, que le sélecteur a rendu (D-063, E4). Un fournisseur ne promet
 * ni écriture atomique ni forme invisible : chaque document créé est noté dans [journal] avant qu'un octet n'y entre, et ce
 * qu'une mort a coupé se retrouve au démarrage ([InterruptedPublications]).
 *
 * Un document non vide est refusé avant d'être ouvert en écriture, ce qui le tronquerait : il se remplace, chez les
 * fournisseurs qui le permettent, par [ReplacementTarget].
 */
internal class ChosenTarget(
    private val lease: DocumentLease,
    private val documents: ChosenDocuments,
    private val destination: Destination.Chosen,
    private val journal: PublicationJournal,
    private val cancellation: CancellationSignal,
) : PublishTarget {
    override fun create(name: String, mimeType: String): Draft = when (destination) {
        is Destination.ChosenDocument -> {
            if (documents.contentOf(destination.uri, cancellation) != Content.Empty) throw AlreadyThereException()
            Document(destination.uri, name)
        }
        is Destination.ChosenFolder -> Document(documents.create(destination.uri, mimeType, name), name)
    }

    override fun close() {
        journal.close()
        lease.close()
    }

    private inner class Document(private val uri: Uri, asked: String) : Draft {
        override var name = asked
            private set

        override fun write(source: File) {
            // Celui que l'utilisateur a tapé dans le sélecteur, ou que le fournisseur a choisi, pas celui demandé.
            name = documents.nameOf(uri, cancellation) ?: name
            journal.created(uri, name)
            documents.overwrite(uri, source, cancellation)
            journal.written(uri)
        }

        override fun finish(): PublishedFile = PublishedFile(uri, name)

        override fun remove(): Boolean = documents.remove(uri)
    }
}
