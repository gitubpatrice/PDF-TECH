package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.FileNames
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PrivateFile
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton

/** Ce qu'est devenu un document qu'on déplace. */
sealed interface LegacyMove {
    data object Moved : LegacyMove

    /** Publié, mais l'original n'a pas pu s'effacer, ou les récents le suivre : il est aux deux endroits. */
    data object Copied : LegacyMove

    /** Rien n'a bougé. */
    data class Refused(val reason: PublishResult.NotPublished) : LegacyMove
}

/** Ce que l'accueil en dit. [isPostponed] : l'utilisateur a déjà répondu « Plus tard ». */
data class LegacyOffer(val count: Int, val sizeBytes: Long, val isPostponed: Boolean)

/** Les documents de la 1.x : les montrer, les sortir dans `Documents/PDF Tech/`, les supprimer (D-065, C). */
@Singleton
class LegacyDocuments internal constructor(
    private val folders: LegacyFolders,
    private val publisher: OutputPublisher,
    private val recents: RecentDocuments,
    private val data: DataStore<Preferences>,
    private val io: CoroutineDispatcher,
    scope: CoroutineScope,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        publisher: OutputPublisher,
        recents: RecentDocuments,
        data: DataStore<Preferences>,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ) : this(LegacyFolders(context), publisher, recents, data, io, scope)

    private val found = MutableStateFlow<List<LegacyDocument>?>(null)
    private val searching = Mutex()

    /** Ce que les récents ont eu à suivre depuis le lancement, pour [catchUp]. */
    private val followed = ConcurrentLinkedQueue<suspend () -> Boolean>()

    /** Nul tant qu'ils ne sont pas cherchés : après la reprise, qui y met encore des copies à l'abri, si elle répond. */
    val documents: StateFlow<List<LegacyDocument>?> = found.asStateFlow()

    /** Un disque qui refuse la lecture ne cache pas les documents : la carte est seulement proposée encore. */
    private val kept = data.data.catch { emit(emptyPreferences()) }

    /** Nul s'il n'y en a aucun, ou tant qu'on ne le sait pas. */
    val offer: StateFlow<LegacyOffer?> = combine(found, kept) { documents, preferences ->
        if (documents.isNullOrEmpty()) return@combine null
        LegacyOffer(documents.size, documents.sumOf(LegacyDocument::sizeBytes), preferences[POSTPONED] == true)
    }.stateIn(scope, SharingStarted.Lazily, null)

    /** « Plus tard » : l'accueil n'insiste plus. Si cela ne s'écrit pas, il le proposera encore : rien de perdu. */
    suspend fun postpone() {
        loadOrFailure { data.edit { it[POSTPONED] = true } }
    }

    /** Une recherche à la fois : commencée avant un effacement, elle ne remplace pas ce qu'une autre a vu après lui. */
    suspend fun refresh() = searching.withLock {
        found.value = withContext(io) { folders.documents() }
    }

    /**
     * La reprise vient seulement de finir : elle a pu écrire, là où ils n'étaient déjà plus, les récents de documents déplacés
     * ou supprimés entre-temps. Ils suivent maintenant.
     */
    suspend fun catchUp() {
        followed.forEach { it() }
        refresh()
    }

    private suspend fun follow(change: suspend () -> Boolean): Boolean {
        // Noté d'abord : la reprise peut écrire pendant ce changement.
        followed += change
        return change()
    }

    /**
     * Publie [document], relu une fois publié, puis efface l'original : une étape manquée le laisse où il est. Publié, il
     * n'attend plus personne : une annulation ne le laisserait qu'en double.
     */
    suspend fun move(document: LegacyDocument): LegacyMove {
        val destination = Destination.AppFolder(folder = document.name.takeIf { document.source.isDirectory })
        val result = publisher.publishForGood(document.files.map(::privateFile), destination)
        return withContext(NonCancellable) {
            when (result) {
                is PublishResult.NotPublished -> LegacyMove.Refused(result)
                is PublishResult.Published -> leave(document, result.files.first().ref)
            }
        }
    }

    /** Supprime [document]. Faux s'il en reste quelque chose. */
    suspend fun delete(document: LegacyDocument): Boolean = withContext(NonCancellable) {
        val isErased = withContext(io) { folders.erase(document) }
        if (isErased) follow { recents.forget(refOf(document)) }
        refresh()
        isErased
    }

    /** [document] est maintenant [published] : les récents l'y suivent, puis l'original s'efface. */
    private suspend fun leave(document: LegacyDocument, published: DocumentRef): LegacyMove {
        val isLeft = follow { recents.move(refOf(document), published) } && withContext(io) { folders.erase(document) }
        refresh()
        return if (isLeft) LegacyMove.Moved else LegacyMove.Copied
    }

    private fun refOf(document: LegacyDocument) = DocumentRef.Local(document.source.path)

    private fun privateFile(file: File) = PrivateFile(
        file = file,
        name = FileNames.safe(file.name) ?: file.name,
        mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream",
    )

    private companion object {
        val POSTPONED = booleanPreferencesKey("legacy_postponed")
    }
}
