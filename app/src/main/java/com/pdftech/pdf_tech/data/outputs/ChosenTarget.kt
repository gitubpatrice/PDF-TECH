package com.pdftech.pdf_tech.data.outputs

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.FingerprintDigest
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException

/**
 * « Enregistrer sous… » : le document, ou le dossier, que le sélecteur a rendu (D-063, E4). Un fournisseur ne promet ni
 * écriture atomique ni forme invisible : chaque document créé est noté dans [journal] avant qu'un octet n'y entre, et ce
 * qu'une mort a coupé se retrouve au démarrage ([InterruptedPublications]).
 *
 * Le document choisi peut exister déjà : le sélecteur demande lui-même « remplacer ? » et rend son URI. Non vide, il est
 * refusé avant d'être ouvert en écriture, ce qui le tronquerait. Vide se lit, ne se demande pas : la taille qu'annonce un
 * fournisseur peut être fausse (D5).
 */
internal class ChosenTarget(
    private val resolver: ContentResolver,
    private val destination: Destination,
    journal: File,
    count: Int,
) : PublishTarget {
    private val chosen = when (destination) {
        is Destination.ChosenDocument -> destination.document
        is Destination.ChosenFolder -> destination.tree
        is Destination.AppFolder -> error("pas une destination choisie")
    }
    private val journal = PublicationJournal(journal, chosen, count)
    private val lease = PermissionLease.take(resolver, chosen)

    override fun create(name: String, mimeType: String): Draft {
        val document = if (destination is Destination.ChosenDocument) {
            if (contentOf(resolver, chosen) != Content.Empty) throw AlreadyThereException()
            chosen
        } else {
            val folder = DocumentsContract.buildDocumentUriUsingTree(chosen, DocumentsContract.getTreeDocumentId(chosen))
            DocumentsContract.createDocument(resolver, folder, mimeType, name) ?: throw IOException("document non créé")
        }
        return Document(document, name)
    }

    override fun close() {
        journal.close()
        lease.close()
    }

    private inner class Document(private val uri: Uri, asked: String) : Draft {
        override var name = asked
            private set

        override fun write(source: File, checkpoint: () -> Unit) {
            // Celui que l'utilisateur a tapé dans le sélecteur, ou que le fournisseur a choisi, pas celui demandé.
            name = displayName(resolver, uri) ?: name
            journal.created(uri, name)
            val written = copy(source, checkpoint)
            // Chez un fournisseur de l'appareil, la relecture coûte peu, et dit que c'est fait. En ligne, « écrit » veut
            // dire « remis au fournisseur ».
            if (uri.authority in LOCAL_AUTHORITIES && fingerprint() != written) throw IOException("relecture différente")
            journal.written(uri)
        }

        // « wt » : depuis Android 10, « w » seul ne tronque plus.
        private fun copy(source: File, checkpoint: () -> Unit): FileFingerprint {
            val digest = FingerprintDigest()
            val descriptor = resolver.openFileDescriptor(uri, "wt") ?: throw FileNotFoundException("document non ouvert")
            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { target ->
                source.copyInto(target, checkpoint, digest::update)
                sync(target.fd)
                descriptor.checkError()
            }
            return digest.finish()
        }

        private fun fingerprint(): FileFingerprint {
            val digest = FingerprintDigest()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            resolver.openInputStream(uri)?.use { source ->
                generateSequence { source.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, it) }
            }
            return digest.finish()
        }

        override fun finish(): PublishedFile = PublishedFile(uri, name)

        override fun remove(): Boolean = remove(resolver, uri)
    }

    /** Ce que la lecture d'un document en dit. */
    enum class Content {
        Empty,
        Missing,

        /** Il contient quelque chose, ou ne se lit pas : dans le doute, il n'est ni écrit ni supprimé. */
        Unknown,
    }

    companion object {
        /** Les fournisseurs de l'appareil, par leur autorité exacte (D-063, E5.7). */
        val LOCAL_AUTHORITIES = setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "media",
        )

        fun contentOf(resolver: ContentResolver, uri: Uri): Content = try {
            val empty = resolver.openInputStream(uri)?.use { it.read() < 0 } ?: false
            if (empty) Content.Empty else Content.Unknown
        } catch (expected: FileNotFoundException) {
            Content.Missing
        } catch (expected: IOException) {
            Content.Unknown
        }

        /** Supprime le document [uri] ; vrai aussi s'il n'était plus là. */
        fun remove(resolver: ContentResolver, uri: Uri): Boolean = try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (expected: FileNotFoundException) {
            true
        }

        private fun displayName(resolver: ContentResolver, uri: Uri): String? =
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { row ->
                if (row.moveToFirst()) row.getString(0) else null
            }

        /** Jusqu'au disque, si c'en est un : un tube ou une socket ne se synchronise pas. */
        private fun sync(descriptor: FileDescriptor) {
            try {
                Os.fsync(descriptor)
            } catch (failed: ErrnoException) {
                if (failed.errno != OsConstants.EINVAL && failed.errno != OsConstants.EROFS) throw IOException(failed)
            }
        }
    }
}

/**
 * La permission sur un document choisi, prise durable le temps d'une publication : sans elle, l'appli relancée après une
 * mort ne pourrait plus rien y retirer. Rendue à la fin, sauf si l'appli l'avait déjà (celle d'un document récent). Au
 * mieux : un fournisseur peut ne pas la donner.
 */
internal class PermissionLease private constructor(private val giveBack: () -> Unit) : AutoCloseable {
    override fun close() = giveBack()

    companion object {
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        fun take(resolver: ContentResolver, uri: Uri): PermissionLease {
            val held = resolver.persistedUriPermissions.any { it.uri == uri }
            val taken = !held && attempt { resolver.takePersistableUriPermission(uri, ACCESS) }
            return PermissionLease { if (taken) release(resolver, uri) }
        }

        fun release(resolver: ContentResolver, uri: Uri) {
            attempt { resolver.releasePersistableUriPermission(uri, ACCESS) }
        }

        private fun attempt(call: () -> Unit): Boolean = try {
            call()
            true
        } catch (expected: SecurityException) {
            false
        }
    }
}
