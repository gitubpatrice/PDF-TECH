package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** Le type des documents que l'appli reçoit et rend. */
const val PDF_TYPE = "application/pdf"

/** Ce qu'un fournisseur dit d'un document : ni l'un ni l'autre n'est sûr, ni même toujours donné. */
data class DocumentInfo(
    /** Sans danger ([FileNames.safe]) ; nul s'il n'en donne pas. */
    val name: String?,
    /** Annoncée, jamais vérifiée : à montrer, pas à croire. */
    val size: Long?,
) {
    /** Son fournisseur n'en a rien dit : ce n'est pas la preuve qu'il est parti (D-070, 2). */
    val isSilent: Boolean get() = name == null && size == null
}

/**
 * L'adresse de [file] chez notre fournisseur, pour une autre appli ; nul s'il n'est pas de ceux que l'utilisateur range. Le seul
 * endroit où une adresse se prête, donc la seule borne : `file_paths.xml` ne sait pas nommer une carte SD (D-069, 7).
 */
internal fun Context.lentAddressOf(file: File): Uri? =
    if (sharedVolumes().holds(file)) FileProvider.getUriForFile(this, "$packageName.fileprovider", file) else null

/** Ce que dit de [uri] son fournisseur, le seul endroit où un nom reçu se lit (D-063, C3) ; nul s'il n'en dit rien. */
internal fun Context.describeProviderFile(uri: Uri, cancellation: CancellationSignal): DocumentInfo? {
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return contentResolver.query(uri, columns, null, null, null, cancellation)?.use { row ->
        if (!row.moveToFirst()) return null
        DocumentInfo(row.text(OpenableColumns.DISPLAY_NAME)?.let(FileNames::safe), row.number(OpenableColumns.SIZE))
    }
}

/**
 * Le fichier de [uri], ouvert dans [mode] chez son fournisseur : en ligne, il peut faire attendre des minutes, et
 * [cancellation] va jusqu'à lui.
 *
 * Chez un fournisseur de documents, `openFileDescriptor` le perdrait : en lecture, Android passe par `openTypedAssetFile`,
 * que `DocumentsProvider` sert sans le signal reçu. Un document en ligne continuerait à se télécharger une fois l'outil
 * quitté. Un fournisseur que `isDocumentUri` ne verrait pas ne perd que cela.
 */
internal fun Context.openProviderFile(uri: Uri, mode: String, cancellation: CancellationSignal?): ParcelFileDescriptor {
    val descriptor = if (DocumentsContract.isDocumentUri(this, uri)) {
        openDocument(uri, mode, cancellation)
    } else {
        contentResolver.openFileDescriptor(uri, mode, cancellation)
    }
    return descriptor ?: throw FileNotFoundException("rien d'ouvert")
}

private fun Context.openDocument(uri: Uri, mode: String, cancellation: CancellationSignal?): ParcelFileDescriptor? {
    val provider = contentResolver.acquireUnstableContentProviderClient(uri) ?: throw FileNotFoundException("fournisseur absent")
    return try {
        provider.use { it.openFile(uri, mode, cancellation) }
    } catch (dead: RemoteException) {
        throw IOException(dead)
    }
}
