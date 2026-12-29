package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.files.describeProviderFile
import java.time.Instant

/** Les dossiers confiés par le sélecteur d'Android, lus chez leur fournisseur (D-066, E2). */
internal class ProviderFolders(private val context: Context) {
    fun list(folder: Uri, cancellation: CancellationSignal): Listing {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(folder))
        val rows = context.contentResolver.query(children, COLUMNS, null, null, null, cancellation) ?: return Listing.Gone
        val folders = mutableListOf<FoundFolder>()
        val documents = mutableListOf<FoundDocument>()
        rows.use { row ->
            while (row.moveToNext()) {
                val id = row.text(Document.COLUMN_DOCUMENT_ID) ?: continue
                val address = DocumentsContract.buildDocumentUriUsingTree(folder, id)
                val name = row.text(Document.COLUMN_DISPLAY_NAME)?.let(FileNames::safe)
                when {
                    row.isFolder() -> folders += FoundFolder(Place.Tree(address), name.orEmpty())
                    row.isPdf() -> documents += documentAt(row, address, name)
                }
            }
        }
        return Listing.Found(context.describeProviderFile(folder, cancellation)?.name, folders, documents)
    }

    private fun documentAt(row: Cursor, address: Uri, name: String?) = FoundDocument(
        ref = DocumentRef.Provider(address),
        info = DocumentInfo(name, row.number(Document.COLUMN_SIZE)),
        modifiedAt = row.number(Document.COLUMN_LAST_MODIFIED)?.let(Instant::ofEpochMilli),
    )

    private fun Cursor.isFolder() = text(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR

    private fun Cursor.isPdf() =
        text(Document.COLUMN_MIME_TYPE) == PDF_TYPE || text(Document.COLUMN_DISPLAY_NAME)?.isPdfName() == true

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
