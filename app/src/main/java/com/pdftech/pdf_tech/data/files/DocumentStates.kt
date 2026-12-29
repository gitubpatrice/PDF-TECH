package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.BaseColumns
import android.provider.MediaStore
import com.pdftech.pdf_tech.core.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** Ce qu'est devenu un document de nos listes, pour autant qu'on le sache sans l'ouvrir. */
enum class DocumentState {
    Available,

    /** Supprimé, déplacé, ou sur une carte retirée. */
    Missing,

    /** Il est peut-être là : Android ne nous le laisse plus, ou ne nous le laissera pas la prochaine fois. */
    AccessLost,
}

/**
 * Le seul juge de ce qui se rouvrira un autre jour (D-067, 3) : l'accueil le montre, et n'entre dans les récents que ce qu'il
 * dit disponible. Aucun fournisseur d'une autre appli n'est interrogé : en ligne, il ferait attendre.
 */
class DocumentStates @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val access: DocumentAccess,
    private val documents: Documents,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val resolver: ContentResolver = context.contentResolver

    suspend fun of(refs: Collection<DocumentRef>): Map<DocumentRef, DocumentState> = withContext(io) {
        val elsewhere = refs.filterIsInstance<DocumentRef.Provider>()
        val (media, foreign) = elsewhere.partition { it.address.authority == MediaStore.AUTHORITY }
        val durable = access.durableAmong(foreign.map(DocumentRef.Provider::address))
        buildMap {
            refs.filterIsInstance<DocumentRef.Local>().forEach { put(it, stateOf(File(it.path))) }
            foreign.forEach { put(it, if (it.address in durable) DocumentState.Available else DocumentState.AccessLost) }
            media.groupBy { it.address.parent() }.forEach { (collection, rows) -> putAll(statesIn(collection, rows)) }
        }
    }

    /** Ce qui se sait de [ref], s'il se rouvrira un autre jour ; nul sinon. */
    suspend fun describeIfAvailable(ref: DocumentRef): DocumentInfo? =
        if (of(listOf(ref))[ref] == DocumentState.Available) documents.describe(ref) else null

    private fun stateOf(file: File): DocumentState = when {
        !file.isFile -> DocumentState.Missing
        !file.canRead() -> DocumentState.AccessLost
        else -> DocumentState.Available
    }

    /**
     * Une requête pour tous les documents d'une collection. Une ligne qu'Android ne nous montre pas n'est pas à nous : effacée,
     * ou d'une autre appli, qui nous la prête pour cette fois (D-068, 5).
     */
    private fun statesIn(collection: Uri, rows: List<DocumentRef.Provider>): Map<DocumentRef.Provider, DocumentState> = try {
        val shown = idsIn(collection, rows.mapNotNull { it.id })
        rows.associateWith {
            when {
                it.id in shown -> DocumentState.Available
                isLent(it.address) -> DocumentState.AccessLost
                else -> DocumentState.Missing
            }
        }
    } catch (expected: SecurityException) {
        // Sous Android 8 et 9, sans la permission de stockage.
        rows.associateWith { DocumentState.AccessLost }
    } catch (expected: IllegalArgumentException) {
        // Un volume que MediaStore ne connaît plus.
        rows.associateWith { DocumentState.Missing }
    }

    private fun isLent(document: Uri): Boolean = context.checkUriPermission(
        document,
        Process.myPid(),
        Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    private fun idsIn(collection: Uri, ids: List<Long>): Set<Long> {
        val named = "${BaseColumns._ID} IN (${ids.joinToString()})"
        return resolver.query(collection, arrayOf(BaseColumns._ID), named, null, null)?.use { rows ->
            generateSequence { if (rows.moveToNext()) rows.getLong(0) else null }.toSet()
        }.orEmpty()
    }

    private val DocumentRef.Provider.id: Long? get() = address.lastPathSegment?.toLongOrNull()

    private fun Uri.parent(): Uri = buildUpon().path(pathSegments.dropLast(1).joinToString("/")).build()
}
