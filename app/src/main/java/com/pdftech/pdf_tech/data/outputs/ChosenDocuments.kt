package com.pdftech.pdf_tech.data.outputs

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.data.files.openProviderFile
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.FingerprintDigest
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/**
 * Les documents que le sélecteur a rendus, lus et écrits chez leur fournisseur, qui n'est jamais cru sur parole : « vide »
 * se lit, « écrit » se relit (D-063, D5 et E4). [local] : les autorités exactes des fournisseurs de l'appareil.
 *
 * Un fournisseur en ligne peut faire attendre : ce qui s'annule prend un signal, qui va jusqu'à lui.
 */
internal class ChosenDocuments(private val context: Context, private val local: Set<String> = LOCAL_AUTHORITIES) {
    /** Ce que la lecture d'un document en dit. */
    enum class Content {
        Empty,
        Missing,

        /** Il contient quelque chose, ou ne se lit pas : dans le doute, il n'est pas vide. */
        Unknown,
    }

    private val resolver: ContentResolver = context.contentResolver

    /** Vrai chez un fournisseur de l'appareil, où ce qui est écrit se relit : ailleurs, « écrit » n'est que « remis ». */
    fun isLocal(document: Uri): Boolean = document.authority in local

    fun contentOf(document: Uri, cancellation: CancellationSignal? = null): Content = try {
        val descriptor = context.openProviderFile(document, READ, cancellation)
        val empty = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.read() < 0 }
        if (empty) Content.Empty else Content.Unknown
    } catch (expected: FileNotFoundException) {
        Content.Missing
    } catch (expected: IOException) {
        Content.Unknown
    }

    /** Le nom que l'utilisateur lui voit ; nul si le fournisseur ne le dit pas. */
    fun nameOf(document: Uri, cancellation: CancellationSignal): String? {
        val name = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return resolver.query(document, name, null, null, null, cancellation)?.use { row ->
            if (row.moveToFirst()) row.getString(0) else null
        }
    }

    /** Un document vide de plus dans le dossier [tree]. */
    fun create(tree: Uri, mimeType: String, name: String): Uri {
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return DocumentsContract.createDocument(resolver, folder, mimeType, name) ?: throw IOException("document non créé")
    }

    fun fingerprintOf(document: Uri): FileFingerprint {
        val digest = FingerprintDigest()
        read(document, cancellation = null, digest::update)
        return digest.finish()
    }

    /** Copie [document] dans [file], jusqu'au disque, et rend son empreinte. */
    fun copyTo(document: Uri, file: File, cancellation: CancellationSignal): FileFingerprint {
        val digest = FingerprintDigest()
        FileOutputStream(file).use { target ->
            read(document, cancellation) { bytes, count ->
                target.write(bytes, 0, count)
                digest.update(bytes, count)
            }
            target.fd.sync()
        }
        return digest.finish()
    }

    /**
     * Met [source] à la place de ce que [document] contenait, jusqu'au disque. Chez un fournisseur de l'appareil, la
     * relecture coûte peu, et dit que c'est fait ; en ligne, « écrit » veut dire « remis au fournisseur ».
     */
    fun overwrite(document: Uri, source: File, cancellation: CancellationSignal? = null) {
        val digest = FingerprintDigest()
        val descriptor = context.openProviderFile(document, OVERWRITE, cancellation)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { target ->
            source.copyInto(target, cancellation, digest::update)
            sync(target.fd)
            descriptor.checkError()
        }
        val written = digest.finish()
        if (isLocal(document) && fingerprintOf(document) != written) throw IOException("relecture différente")
    }

    /** Supprime [document] ; vrai aussi s'il n'était plus là. */
    fun remove(document: Uri): Boolean = try {
        DocumentsContract.deleteDocument(resolver, document)
    } catch (expected: FileNotFoundException) {
        true
    }

    private fun read(document: Uri, cancellation: CancellationSignal?, seen: (ByteArray, Int) -> Unit) {
        val descriptor = context.openProviderFile(document, READ, cancellation)
        // Ce flux-là dit aussi, à la fin, qu'un tube a été abandonné en route : il passerait sinon pour un document entier.
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.forEachChunk(cancellation, seen) }
    }

    companion object {
        private const val READ = "r"

        // « w » seul ne tronque plus depuis Android 10.
        private const val OVERWRITE = "wt"

        /** Les fournisseurs de l'appareil, par leur autorité exacte (D-063, E5.7). */
        val LOCAL_AUTHORITIES = setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "media",
        )
    }
}

/** Jusqu'au disque, si c'en est un : un tube ou une socket ne se synchronise pas. */
private fun sync(descriptor: FileDescriptor) {
    try {
        Os.fsync(descriptor)
    } catch (failed: ErrnoException) {
        if (failed.errno != OsConstants.EINVAL && failed.errno != OsConstants.EROFS) throw IOException(failed)
    }
}
