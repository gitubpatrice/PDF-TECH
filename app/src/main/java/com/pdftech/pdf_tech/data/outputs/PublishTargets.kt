package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import androidx.core.content.FileProvider
import com.pdftech.pdf_tech.data.files.FileNames
import java.io.File
import java.time.LocalDateTime
import java.util.UUID

/**
 * Où sont les destinations sur ce téléphone, et comment on y écrit : MediaStore depuis Android 10, des fichiers avant.
 * [claims] dit les documents que l'appli tient déjà ; [suspended] reçoit un remplacement dont l'original n'est pas remis.
 */
internal class PublishTargets(
    private val context: Context,
    private val claims: DocumentClaims,
    private val suspended: (Replacement) -> Unit,
    private val documents: ChosenDocuments = ChosenDocuments(context),
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    /** [destination], ouverte pour [count] sorties ; [cancellation] arrête ce qui s'y écrit, jusque chez un fournisseur. */
    fun open(destination: Destination, count: Int, cancellation: CancellationSignal): PublishTarget = when (destination) {
        is Destination.AppFolder -> appFolder(destination.folder?.let(FileNames::safe), cancellation)
        is Destination.Chosen -> {
            val replaced = destination is Destination.ChosenDocument && isReplaced(destination.uri, cancellation)
            val lease = DocumentLease.take(context.contentResolver, claims, destination.uri)
            val recovery = recoveryFolder(context)
            if (replaced) {
                ReplacementTarget(lease, documents, destination.uri, recovery, cancellation, suspended)
            } else {
                val journal = PublicationJournal.fileIn(recovery, UUID.randomUUID().toString())
                ChosenTarget(lease, documents, destination, PublicationJournal(journal, destination.uri, count), cancellation)
            }
        }
    }

    /** Il contient quelque chose, et son fournisseur est de ceux où un remplacement coupé se répare (D-063, E4 bis). */
    private fun isReplaced(document: Uri, cancellation: CancellationSignal): Boolean =
        documents.isLocal(document) && documents.contentOf(document, cancellation) == ChosenDocuments.Content.Unknown

    /** Le dossier de l'appli, ou son sous-dossier [folder]. */
    private fun appFolder(folder: String?, cancellation: CancellationSignal): PublishTarget =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val path = listOfNotNull(Environment.DIRECTORY_DOCUMENTS, APP_FOLDER, folder).joinToString("/")
            MediaStoreTarget(context.contentResolver, context.packageName, path, cancellation, now)
        } else {
            SharedFolderTarget(
                folder = folder?.let { File(sharedFolder(), it) } ?: sharedFolder(),
                cancellation = cancellation,
                now = now,
                uriOf = { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) },
                published = { MediaScannerConnection.scanFile(context, arrayOf(it.path), null, null) },
            )
        }

    companion object {
        private const val APP_FOLDER = "PDF Tech"

        /** `Documents/PDF Tech/`, sous Android 8 et 9. */
        @Suppress("DEPRECATION") // Remplacé par MediaStore dès Android 10, où cette voie ne sert plus.
        fun sharedFolder(): File =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), APP_FOLDER)

        /** Ce qu'une mort ne doit pas effacer : hors du cache, et jamais touché par la purge des espaces (R-19). */
        fun recoveryFolder(context: Context): File = File(context.noBackupFilesDir, "recovery")
    }
}
