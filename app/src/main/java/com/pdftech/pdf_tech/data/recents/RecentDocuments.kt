package com.pdftech.pdf_tech.data.recents

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.data.files.DocumentRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** Les documents récents, du plus récemment ouvert au plus ancien. */
@Singleton
class RecentDocuments internal constructor(
    private val data: DataStore<Preferences>,
    private val entry: RecentsEntry,
    io: CoroutineDispatcher,
    scope: CoroutineScope,
) {
    @Inject
    constructor(
        data: DataStore<Preferences>,
        @IoDispatcher io: CoroutineDispatcher,
        @AppScope scope: CoroutineScope,
    ) : this(data, RecentsEntry(), io, scope)

    /** Nul tant qu'ils ne sont pas lus. Vide tant que le Keystore ne répond pas ; la liste gardée, elle, reste intacte. */
    val documents: StateFlow<List<RecentDocument>?> = data.data
        .map { preferences -> loadOrFailure { entry.of(preferences) }.getOrDefault(emptyList()) }
        .flowOn(io)
        .stateIn(scope, SharingStarted.Lazily, null)

    /** Le document [from] est maintenant [to]. Faux si rien n'a pu s'écrire. */
    suspend fun move(from: DocumentRef, to: DocumentRef): Boolean = change { it.moved(from, to) }

    /** Oublie [ref]. Faux si rien n'a pu s'écrire. */
    suspend fun forget(ref: DocumentRef): Boolean = change { recents -> recents.filterNot { it.ref == ref } }

    /** Une liste qui ne se lit pas ne se réécrit pas non plus : l'exception abandonne l'écriture (D-065, A5). */
    private suspend fun change(edit: (List<RecentDocument>) -> List<RecentDocument>): Boolean = loadOrFailure {
        data.edit { preferences ->
            val current = entry.of(preferences)
            val edited = edit(current)
            if (edited != current) entry.put(preferences, edited)
        }
    }.isSuccess
}
