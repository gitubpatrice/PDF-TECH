package com.pdftech.pdf_tech.data.outputs

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import com.pdftech.pdf_tech.data.files.FileNames
import java.io.File
import java.time.LocalDateTime
import java.util.UUID

/** Où sont les destinations sur ce téléphone, et comment on y écrit : MediaStore depuis Android 10, des fichiers avant. */
internal class PublishTargets(private val context: Context, private val now: () -> LocalDateTime = LocalDateTime::now) {
    /** [destination], ouverte pour [count] sorties. */
    fun open(destination: Destination, count: Int): PublishTarget = when (destination) {
        is Destination.AppFolder -> appFolder(destination.folder?.let(FileNames::safe))
        is Destination.ChosenDocument, is Destination.ChosenFolder -> {
            val journal = PublicationJournal.fileIn(recoveryFolder(context), UUID.randomUUID().toString())
            ChosenTarget(context.contentResolver, destination, journal, count)
        }
    }

    /** Le dossier de l'appli, ou son sous-dossier [folder]. */
    private fun appFolder(folder: String?): PublishTarget = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val path = listOfNotNull(Environment.DIRECTORY_DOCUMENTS, APP_FOLDER, folder).joinToString("/")
        MediaStoreTarget(context.contentResolver, path, now)
    } else {
        SharedFolderTarget(
            folder = folder?.let { File(sharedFolder(), it) } ?: sharedFolder(),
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
