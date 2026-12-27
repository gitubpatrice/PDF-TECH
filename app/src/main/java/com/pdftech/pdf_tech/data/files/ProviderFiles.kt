package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.IOException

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
