package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.os.CancellationSignal
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.files.SharedVolume
import com.pdftech.pdf_tech.data.files.holds
import com.pdftech.pdf_tech.data.files.ownOutputs
import com.pdftech.pdf_tech.data.files.sharedVolumes
import java.io.File
import java.time.Instant

/** Les dossiers du téléphone, lus par l'appli elle-même : seulement avec l'accès complet (D-066, E5). */
internal class DiskFolders(private val context: Context, private val access: StorageAccess) {
    fun volumes(): Listing {
        if (access.full != FullAccess.On) return Listing.Closed
        return Listing.Found(folders = context.sharedVolumes().map { FoundFolder(Place.Disk(it.directory.path), it.name) })
    }

    fun list(path: String, cancellation: CancellationSignal): Listing {
        val directory = File(path).canonicalFile
        val volumes = context.sharedVolumes()
        if (access.full != FullAccess.On) return Listing.Closed
        val entries = if (volumes.holds(directory)) directory.listFiles() else null
        return when {
            entries != null ->
                Found(volumes, context.ownOutputs(cancellation), cancellation).among(directory, entries.filterNot(File::isHidden))
            directory.exists() -> Listing.Closed
            else -> Listing.Gone
        }
    }

    private class Found(
        private val volumes: List<SharedVolume>,
        private val ours: Map<String, DocumentRef.Provider>,
        private val cancellation: CancellationSignal,
    ) {
        /** En une passe. L'annulation se regarde à chaque fichier : chacun coûte des accès au disque. */
        fun among(directory: File, entries: List<File>): Listing {
            val folders = mutableListOf<FoundFolder>()
            val documents = mutableListOf<FoundDocument>()
            for (entry in entries) {
                cancellation.throwIfCanceled()
                if (entry.isDirectory) {
                    if (volumes.holds(entry)) folders += FoundFolder(Place.Disk(entry.path), entry.name)
                } else if (FileNames.isPdf(entry.name)) {
                    documents += documentOf(entry)
                }
            }
            // Le dossier d'un volume porte un numéro ; l'utilisateur ne connaît que le nom du volume.
            return Listing.Found(volumes.find { it.directory == directory }?.name ?: directory.name, folders, documents)
        }

        private fun documentOf(file: File) = FoundDocument(
            ref = ours[file.path] ?: DocumentRef.Local(file.path),
            info = DocumentInfo(FileNames.safe(file.name), file.length()),
            modifiedAt = Instant.ofEpochMilli(file.lastModified()),
        )
    }
}
