package com.pdftech.pdf_tech.data.recents

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Les documents récents, du plus récemment ouvert au plus ancien. Leur permission durable tient tant qu'ils y sont. */
@Singleton
class RecentDocuments internal constructor(
    private val data: DataStore<Preferences>,
    private val entry: RecentsEntry,
    private val access: DocumentAccess,
    private val io: CoroutineDispatcher,
    scope: CoroutineScope,
) {
    @Inject
    constructor(
        data: DataStore<Preferences>,
        access: DocumentAccess,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ) : this(data, RecentsEntry(), access, io, scope)

    /** Un changement après l'autre : le dernier écrit est aussi le dernier à dire ce qui se garde. */
    private val changing = Mutex()

    /** Nul tant qu'ils ne sont pas lus. Vide tant que le Keystore ne répond pas ; la liste gardée, elle, reste intacte. */
    val documents: StateFlow<List<RecentDocument>?> = data.data
        .map { preferences -> loadOrFailure { entry.of(preferences) }.getOrDefault(emptyList()) }
        .flowOn(io)
        .stateIn(scope, SharingStarted.Lazily, null)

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
