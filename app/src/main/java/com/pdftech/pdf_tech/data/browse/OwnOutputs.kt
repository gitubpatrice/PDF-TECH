package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.number
import com.pdftech.pdf_tech.data.files.text

/** L'adresse de notre sortie [id], celle que sa publication a rendue. */
internal fun ownOutputAt(id: Long) =
    DocumentRef.Provider(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY, id))

/**
 * L'adresse de chacune de nos sorties, par son chemin : l'explorateur la rend au lieu du chemin, sinon le même document serait
 * deux fois dans les récents (D-069, 3). Vide avant Android 10, où l'adresse est le chemin.
 */
@Suppress("DEPRECATION") // DATA : le chemin, par quoi l'explorateur connaît ses fichiers.
internal fun Context.ownOutputs(cancellation: CancellationSignal): Map<String, DocumentRef.Provider> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyMap()
    val rows = contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        arrayOf(FileColumns._ID, FileColumns.DATA),
        "${FileColumns.OWNER_PACKAGE_NAME} = ?",
        arrayOf(packageName),
        null,
        cancellation,
    )
    return rows?.use { row ->
        buildMap {
            while (row.moveToNext()) {
                val path = row.text(FileColumns.DATA)
                val id = row.number(FileColumns._ID)
                if (path != null && id != null) put(path, ownOutputAt(id))
            }
        }
    }.orEmpty()
}
