package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.BaseColumns
import android.provider.MediaStore
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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
        val (media, foreign) = elsewhere.partition { it.isRow }
        val durable = access.durableAmong(foreign.map(DocumentRef.Provider::address))
        buildMap {
            refs.filterIsInstance<DocumentRef.Local>().forEach { put(it, stateOf(File(it.path))) }
            foreign.forEach { put(it, if (it.address in durable) DocumentState.Available else DocumentState.AccessLost) }
            media.groupBy { it.address.parent() }.forEach { (collection, rows) -> putAll(statesIn(collection, rows)) }
        }
    }

    /**
     * Ce qu'est devenu [ref], seul ; nul si rien ne s'en sait. Effacé par un explorateur, un fichier peut laisser sa ligne dans
     * MediaStore, toujours jusqu'à Android 10 : disponible, elle se prouve ici en l'ouvrant, ce qui coûterait trop pour une
     * liste entière (D-072).
     */
    suspend fun of(ref: DocumentRef): DocumentState? {
        val state = of(listOf(ref))[ref]
        if (state != DocumentState.Available || (ref as? DocumentRef.Provider)?.isRow != true) return state
        return when (documents.problemOf(ref)) {
            null -> DocumentState.Available
            InputProblem.NOT_FOUND -> DocumentState.Missing
            InputProblem.ACCESS_LOST -> DocumentState.AccessLost
            else -> null
        }
    }

    /** Ce qui se sait de [ref], s'il se rouvrira un autre jour ; nul sinon. */
    suspend fun describeIfAvailable(ref: DocumentRef): DocumentInfo? =
        if (of(ref) == DocumentState.Available) documents.describe(ref) else null

    private fun stateOf(file: File): DocumentState = when {
        !file.isFile -> DocumentState.Missing
        !file.canRead() -> DocumentState.AccessLost
        else -> DocumentState.Available
    }

    /** Une requête pour tous les documents d'une collection. Ceux dont rien ne se sait n'y sont pas. */
    private suspend fun statesIn(collection: Uri, rows: List<DocumentRef.Provider>): Map<DocumentRef.Provider, DocumentState> {
        val shown = loadOrFailure { ownershipIn(collection, rows.mapNotNull { it.id }) }
        return buildMap { rows.forEach { row -> stateOf(row, shown)?.let { put(row, it) } } }
    }

    /**
     * Seule une ligne à nous se rouvrira : une autre ne se voit que par l'accès complet, ou n'est prêtée que pour cette fois
     * (D-068, 5 ; D-070, 3). Nul si MediaStore n'a pas su répondre : rien ne s'affirme alors.
     */
    private fun stateOf(row: DocumentRef.Provider, shown: Result<Map<Long, Boolean>>): DocumentState? {
        val isOurs = shown.getOrNull()?.get(row.id)
        val failure = shown.exceptionOrNull()
        return when {
            isOurs == true -> DocumentState.Available
            // La dernière : sous Android 8 et 9, sans la permission de stockage.
            isOurs == false || isLent(row.address) || failure is SecurityException -> DocumentState.AccessLost
            // La seconde : un volume que MediaStore ne connaît plus.
            failure == null || failure is IllegalArgumentException -> DocumentState.Missing
            else -> null
        }
    }

    private fun isLent(document: Uri): Boolean = context.checkUriPermission(
        document,
        Process.myPid(),
        Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    /** Ceux de [ids] que MediaStore nous montre, et si chacun est à nous ; avant Android 10, il ne le dit pas, et tous le sont. */
    private fun ownershipIn(collection: Uri, ids: List<Long>): Map<Long, Boolean> {
        if (ids.isEmpty()) return emptyMap()
        val isScoped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val columns = listOf(BaseColumns._ID) + if (isScoped) listOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME) else emptyList()
        val rows = resolver.query(collection, columns.toTypedArray(), "${BaseColumns._ID} IN (${ids.joinToString()})", null, null)
            ?: throw IOException("MediaStore ne répond pas")
        return rows.use { row ->
            buildMap { while (row.moveToNext()) put(row.getLong(0), !isScoped || row.isOwnedBy(context)) }
        }
    }

    private val DocumentRef.Provider.isRow: Boolean get() = address.authority == MediaStore.AUTHORITY

    private val DocumentRef.Provider.id: Long? get() = address.lastPathSegment?.toLongOrNull()

    private fun Uri.parent(): Uri = buildUpon().path(pathSegments.dropLast(1).joinToString("/")).build()
}
