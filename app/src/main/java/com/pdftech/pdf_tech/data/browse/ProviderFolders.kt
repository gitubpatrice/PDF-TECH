package com.pdftech.pdf_tech.data.browse

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.pdftech.pdf_tech.core.cancelling
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.files.describeProviderFile
import com.pdftech.pdf_tech.data.files.number
import com.pdftech.pdf_tech.data.files.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/** Les dossiers confiés par le sélecteur d'Android, lus chez leur fournisseur (D-066, E2). */
internal class ProviderFolders(private val context: Context) {
    /**
     * Le contenu de [folder]. En ligne, un fournisseur rend d'abord ce qu'il a, puis prévient : relu alors, ou au bout de
     * [REREAD_MILLIS] s'il l'oublie, jusqu'à ce qu'il ait fini (D-070, 4).
     */
    fun watch(folder: Uri): Flow<Listing> = flow {
        val name = cancelling { context.describeProviderFile(folder, it) }?.name
        do {
            val rows = cancelling { signal -> context.contentResolver.query(childrenOf(folder), COLUMNS, null, null, null, signal) }
            // Ce qu'Android fait d'un dossier que son fournisseur ne trouve pas.
            if (rows == null) emit(Listing.Gone)
            val isLoading = rows?.use { row ->
                val change = row.nextChange()
                val found = contentsOf(folder, name, row)
                emit(found)
                if (found.isLoading) withTimeoutOrNull(REREAD_MILLIS) { change.await() }
                found.isLoading
            }
        } while (isLoading == true)
    }

    private fun childrenOf(folder: Uri): Uri =
        DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(folder))

    /** Se termine quand le fournisseur prévient que ces lignes ont changé. */
    private fun Cursor.nextChange(): CompletableDeferred<Unit> {
        val changed = CompletableDeferred<Unit>()
        registerContentObserver(
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    changed.complete(Unit)
                }
            },
        )
        return changed
    }

    private fun contentsOf(folder: Uri, name: String?, row: Cursor): Listing.Found {
        val folders = mutableListOf<FoundFolder>()
        val documents = mutableListOf<FoundDocument>()
        while (row.moveToNext()) {
            val id = row.text(Document.COLUMN_DOCUMENT_ID) ?: continue
            val address = DocumentsContract.buildDocumentUriUsingTree(folder, id)
            val itsName = row.text(Document.COLUMN_DISPLAY_NAME)?.let(FileNames::safe)
            when {
                row.isFolder() -> folders += FoundFolder(Place.Tree(address), itsName)
                row.isPdf() -> documents += documentAt(row, address, itsName)
            }
        }
        return Listing.Found(
            name = name,
            // Là où l'identifiant est le chemin, deux fichiers de même nom n'en ont qu'un (D-070, 7).
            folders = folders.distinctBy(FoundFolder::place),
            documents = documents.distinctBy(FoundDocument::ref),
            isLoading = row.extras.getBoolean(DocumentsContract.EXTRA_LOADING),
        )
    }

    private fun documentAt(row: Cursor, address: Uri, name: String?) = FoundDocument(
        ref = DocumentRef.Provider(address),
        info = DocumentInfo(name, row.number(Document.COLUMN_SIZE)),
        modifiedAt = row.number(Document.COLUMN_LAST_MODIFIED)?.let(Instant::ofEpochMilli),
    )

    private fun Cursor.isFolder() = text(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR

    private fun Cursor.isPdf() =
        text(Document.COLUMN_MIME_TYPE) == PDF_TYPE || text(Document.COLUMN_DISPLAY_NAME)?.let(FileNames::isPdf) == true

    private companion object {
        const val REREAD_MILLIS = 5_000L

        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
