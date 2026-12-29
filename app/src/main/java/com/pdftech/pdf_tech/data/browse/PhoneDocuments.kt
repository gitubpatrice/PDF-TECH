package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.database.Cursor
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.files.isOwnedBy
import com.pdftech.pdf_tech.data.files.number
import com.pdftech.pdf_tech.data.files.ownOutputAt
import com.pdftech.pdf_tech.data.files.text
import java.io.IOException
import java.time.Instant

/** Tous les volumes ; le nom qu'Android 8 et 9 donnent déjà à leur seul catalogue. */
private const val ALL_VOLUMES = "external"

/** « PDF du téléphone » : ce que le catalogue d'Android nous montre, du plus récent au plus ancien (D-066, E1). */
internal class PhoneDocuments(private val context: Context, private val access: StorageAccess) {
    fun list(cancellation: CancellationSignal): Listing {
        val isScoped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (!isScoped && !access.isPermitted) return Listing.PermissionNeeded
        val seesAll = !isScoped || access.full == FullAccess.On
        val columns = COLUMNS + if (isScoped) listOf(FileColumns.OWNER_PACKAGE_NAME) else emptyList()
        val rows = context.contentResolver.query(
            MediaStore.Files.getContentUri(ALL_VOLUMES),
            columns.toTypedArray(),
            "${FileColumns.MIME_TYPE} = ?",
            arrayOf(PDF_TYPE),
            "${FileColumns.DATE_MODIFIED} DESC",
            cancellation,
        ) ?: throw IOException("MediaStore ne répond pas")
        val found = rows.use { row ->
            generateSequence { if (row.moveToNext()) row else null }.mapNotNull { documentAt(it, seesAll) }.toList()
        }
        return Listing.Found(documents = found, isOnlyOurs = !seesAll)
    }

    @Suppress("DEPRECATION") // DATA : comme pour [COLUMNS].
    private fun documentAt(row: Cursor, seesAll: Boolean): FoundDocument? {
        val ref = refAt(row, seesAll) ?: return null
        // Avant Android 10, le catalogue ne dit pas le nom d'un fichier qui n'est ni son, ni image : il est au bout du chemin.
        val name = row.text(FileColumns.DISPLAY_NAME) ?: row.text(FileColumns.DATA)?.substringAfterLast('/')
        val modifiedAt = row.number(FileColumns.DATE_MODIFIED)?.let(Instant::ofEpochSecond)
        return FoundDocument(ref, DocumentInfo(name?.let(FileNames::safe), row.number(FileColumns.SIZE)), modifiedAt)
    }

    /**
     * L'adresse que les récents donnent à ce document, sinon il y serait deux fois (D-069, 3) : pour nos sorties depuis
     * Android 10, celle de leur publication ; pour les autres, leur chemin, que l'appli ne lit que si elle voit tout.
     */
    private fun refAt(row: Cursor, seesAll: Boolean): DocumentRef? {
        val id = row.number(FileColumns._ID)
        return when {
            id != null && row.isOwnedBy(context) -> ownOutputAt(id)
            seesAll -> row.text(FileColumns.DATA)?.let(DocumentRef::Local)
            else -> null
        }
    }

    private companion object {
        @Suppress("DEPRECATION") // DATA : le chemin réel, que l'accès complet permet d'ouvrir.
        val COLUMNS = listOf(FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.SIZE, FileColumns.DATE_MODIFIED, FileColumns.DATA)
    }
}
