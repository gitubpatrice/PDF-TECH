package com.pdftech.pdf_tech.data.recents

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.files.DocumentStates
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Un récent, et ce qu'il est devenu ; nul tant qu'on ne le sait pas. */
data class ListedDocument(val recent: RecentDocument, val state: DocumentState?)

/** Ce qu'il advient d'un favori demandé. */
enum class FavoriteAnswer {
    Done,

    /** Les favoris sont au complet ([MAX_FAVORITES]). */
    Full,

    /** Ce document ne se rouvrirait pas un autre jour. */
    NotKept,

    /** Le Keystore, ou le disque, n'a pas répondu. */
    NotWritten,
}

/**
 * Les documents récents, du plus récemment ouvert au plus ancien, et le dernier dossier confié. Leur permission durable tient
 * tant qu'ils y sont.
 */
@Singleton
class RecentDocuments internal constructor(
    private val data: DataStore<Preferences>,
    private val entry: RecentsEntry,
    private val access: DocumentAccess,
    private val states: DocumentStates,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(
        data: DataStore<Preferences>,
        access: DocumentAccess,
        states: DocumentStates,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ) : this(data, RecentsEntry(), access, states, io, scope)

    /** Un changement après l'autre : le dernier écrit est aussi le dernier à dire ce qui se garde. */
    private val changing = Mutex()

    /**
     * Nul tant qu'ils ne sont pas lus, ou que le Keystore ne répond pas : une liste vide affirmerait qu'il n'y en a aucun (D-070,
     * 12). La liste gardée, elle, reste intacte.
     */
    val documents: StateFlow<List<RecentDocument>?> = data.data
        .map { preferences -> loadOrFailure { entry.of(preferences) }.getOrNull() }
        .flowOn(io)
        .stateIn(scope, SharingStarted.Lazily, null)

    /** Le dernier dossier que l'utilisateur a confié à l'appli ; nul s'il n'y en a pas, ou s'il ne se lit pas. */
    val folder: StateFlow<ChosenFolder?> = data.data
        .map { preferences -> loadOrFailure { entry.folderOf(preferences) }.getOrNull() }
        .flowOn(io)
        .stateIn(scope, SharingStarted.Lazily, null)

    /**
     * [ref] vient de s'ouvrir, ou d'être enregistré : il passe en tête, s'il pourra se rouvrir un autre jour. Au retour, sa
     * permission est tenue, et qui la tenait aussi peut la lâcher. Le reste n'attend personne, et personne ne l'attend : un
     * fournisseur lent, ou un Keystore muet, figerait un outil (D-067, 2). Rend le travail qui le note.
     */
    suspend fun add(ref: DocumentRef): Job {
        // Celui-ci, pas celui de l'écriture : deux documents ouverts coup sur coup gardent leur ordre.
        val openedAt = Instant.now()
        return noting(ref) { info -> change { it.opened(ref, info, openedAt) } }
    }

    /**
     * L'utilisateur confie [folder] : il remplace le précédent, qui rend sa permission, sauf si un récent la tient encore
     * (D-069, 6). N'attend pas plus qu'[add].
     */
    suspend fun choose(folder: DocumentRef.Provider): Job =
        noting(folder) { info -> write { entry.putFolder(it, ChosenFolder(folder, info.name)) } }

    /**
     * Les récents et leur état. La liste d'abord, les états ensuite, cherchés de nouveau à chaque [checks] ; en attendant, le
     * dernier connu reste.
     */
    fun watch(checks: Flow<Unit>): Flow<List<ListedDocument>> = channelFlow {
        var known = emptyMap<DocumentRef, DocumentState>()
        fun listed(recents: List<RecentDocument>) = recents.map { ListedDocument(it, known[it.ref]) }
        combine(documents.filterNotNull(), checks.onStart { emit(Unit) }) { recents, _ -> recents }.collectLatest { recents ->
            send(listed(recents))
            known = states.of(recents.map(RecentDocument::ref))
            send(listed(recents))
        }
    }

    /** [ref] devient un favori, ou cesse de l'être ; hors de la liste, il y entre d'abord. */
    suspend fun favor(ref: DocumentRef, isFavorite: Boolean): FavoriteAnswer {
        val known = loadOrFailure { withContext(io) { entry.of(data.data.first()) } }.getOrNull()
        if (known?.none { it.ref == ref } == true) add(ref).join()
        var answer = FavoriteAnswer.NotKept
        val isWritten = change { recents ->
            val favored = recents.favored(ref, isFavorite)
            answer = when {
                recents.none { it.ref == ref } -> FavoriteAnswer.NotKept
                favored == null -> FavoriteAnswer.Full
                else -> FavoriteAnswer.Done
            }
            favored ?: recents
        }
        return when {
            !isWritten -> FavoriteAnswer.NotWritten
            // Rien ne dit qu'il ne se rouvrirait pas : c'est son entrée dans la liste qui a manqué (D-071, 5).
            answer == FavoriteAnswer.NotKept && states.of(ref) in REOPENABLE -> FavoriteAnswer.NotWritten
            else -> answer
        }
    }

    /** Le document [from] est maintenant [to]. Faux si rien n'a pu s'écrire. */
    suspend fun move(from: DocumentRef, to: DocumentRef): Boolean = change { it.moved(from, to) }

    /** Oublie [ref]. Faux si rien n'a pu s'écrire. */
    suspend fun forget(ref: DocumentRef): Boolean = change { recents -> recents.filterNot { it.ref == ref } }

    /**
     * Rend à Android les permissions que ni un récent, ni le dossier, ni rien d'autre ne tient. Aucune si les récents ne se
     * lisent pas : une panne du Keystore les ferait toutes passer pour oubliées. Peut ne jamais revenir, comme lui : rien
     * n'attend.
     */
    suspend fun giveBackForgottenAccess() {
        withContext(io) {
            changing.withLock { access.keep(entry.refsIn(data.data.first())) }
            access.giveBackForgotten()
        }
    }

    /**
     * Tient [ref], puis rend le travail qui l'écrit par [note], s'il se rouvrira un autre jour : dans la portée de l'appli, il
     * finit même si l'écran s'en va.
     */
    private suspend fun noting(ref: DocumentRef, note: suspend (DocumentInfo) -> Unit): Job {
        val document = (ref as? DocumentRef.Provider)?.address
        val holding = scope.async(io) { document?.let(access::hold) }
        val noting = scope.launch(io) {
            holding.await()
            try {
                states.describeIfAvailable(ref)?.let { note(it) }
            } finally {
                document?.let(access::letGo)
            }
        }
        holding.await()
        return noting
    }

    private suspend fun change(edit: (List<RecentDocument>) -> List<RecentDocument>): Boolean = write { preferences ->
        val current = entry.of(preferences)
        val edited = edit(current)
        if (edited != current) entry.put(preferences, edited)
    }

    /** Ce qui ne se lit pas ne se réécrit pas non plus : l'exception abandonne l'écriture (D-065, A5). */
    private suspend fun write(edit: (MutablePreferences) -> Unit): Boolean = loadOrFailure {
        changing.withLock {
            var kept = emptyList<DocumentRef>()
            data.edit { preferences ->
                edit(preferences)
                kept = entry.refsIn(preferences)
            }
            access.keep(kept)
        }
    }.isSuccess

    private companion object {
        /** Et ceux dont rien ne se sait. */
        val REOPENABLE = setOf(DocumentState.Available, null)
    }
}
