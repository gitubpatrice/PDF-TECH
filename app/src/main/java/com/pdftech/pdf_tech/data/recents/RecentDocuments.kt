package com.pdftech.pdf_tech.data.recents

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentAccess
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

    /** Ce document ne se rouvrirait pas un autre jour, ou rien n'a pu s'écrire. */
    NotKept,
}

/** Les documents récents, du plus récemment ouvert au plus ancien. Leur permission durable tient tant qu'ils y sont. */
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

    /** Nul tant qu'ils ne sont pas lus. Vide tant que le Keystore ne répond pas ; la liste gardée, elle, reste intacte. */
    val documents: StateFlow<List<RecentDocument>?> = data.data
        .map { preferences -> loadOrFailure { entry.of(preferences) }.getOrDefault(emptyList()) }
        .flowOn(io)
        .stateIn(scope, SharingStarted.Lazily, null)

    /**
     * [ref] vient de s'ouvrir, ou d'être enregistré : il passe en tête, s'il pourra se rouvrir un autre jour. Au retour, sa
     * permission est tenue, et qui la tenait aussi peut la lâcher. Le reste n'attend personne, et personne ne l'attend : un
     * fournisseur lent, ou un Keystore muet, figerait un outil (D-067, 2).
     */
    suspend fun add(ref: DocumentRef) {
        adding(ref)
    }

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
        if (documents.filterNotNull().first().none { it.ref == ref }) adding(ref).join()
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
        return if (isWritten) answer else FavoriteAnswer.NotKept
    }

    /** Le document [from] est maintenant [to]. Faux si rien n'a pu s'écrire. */
    suspend fun move(from: DocumentRef, to: DocumentRef): Boolean = change { it.moved(from, to) }

    /** Oublie [ref]. Faux si rien n'a pu s'écrire. */
    suspend fun forget(ref: DocumentRef): Boolean = change { recents -> recents.filterNot { it.ref == ref } }

    /**
     * Rend à Android les permissions que ni un récent, ni rien d'autre ne tient. Aucune si les récents ne se lisent pas : une
     * panne du Keystore les ferait toutes passer pour oubliées. Peut ne jamais revenir, comme lui : rien n'attend.
     */
    suspend fun giveBackForgottenAccess() {
        withContext(io) {
            keepingAccess { entry.of(data.data.first()) }
            access.giveBackForgotten()
        }
    }

    /** Tient [ref], puis rend le travail qui le note : dans la portée de l'appli, il finit même si l'écran s'en va. */
    private suspend fun adding(ref: DocumentRef): Job {
        // Celui-ci, pas celui de l'écriture : deux documents ouverts coup sur coup gardent leur ordre.
        val openedAt = Instant.now()
        val document = (ref as? DocumentRef.Provider)?.address
        val holding = scope.async(io) { document?.let(access::hold) }
        val noting = scope.launch(io) {
            holding.await()
            try {
                states.describeIfAvailable(ref)?.let { info -> change { it.opened(ref, info, openedAt) } }
            } finally {
                document?.let(access::letGo)
            }
        }
        holding.await()
        return noting
    }

    /** Une liste qui ne se lit pas ne se réécrit pas non plus : l'exception abandonne l'écriture (D-065, A5). */
    private suspend fun change(edit: (List<RecentDocument>) -> List<RecentDocument>): Boolean = loadOrFailure {
        keepingAccess {
            var edited = emptyList<RecentDocument>()
            data.edit { preferences ->
                val current = entry.of(preferences)
                edited = edit(current)
                if (edited != current) entry.put(preferences, edited)
            }
            edited
        }
    }.isSuccess

    private suspend fun keepingAccess(recents: suspend () -> List<RecentDocument>) =
        changing.withLock { access.keep(recents().map(RecentDocument::ref)) }
}
