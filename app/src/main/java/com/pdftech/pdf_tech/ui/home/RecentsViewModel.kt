package com.pdftech.pdf_tech.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.core.TextSearch
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.recents.ListedDocument
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Les documents de l'accueil : à reprendre, favoris, récents. */
@HiltViewModel
class RecentsViewModel @Inject constructor(recents: RecentDocuments) : ViewModel() {
    private val checks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Nul tant qu'ils ne sont pas lus : une liste vide se dirait trop tôt. */
    val documents: StateFlow<List<ListedDocument>?> = recents.watch(checks).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Cherche de nouveau ce que les documents sont devenus : l'utilisateur revient peut-être de son explorateur. */
    fun check() {
        checks.tryEmit(Unit)
    }
}

/** Le document qu'on quittait, s'il se rouvre encore. */
internal fun List<ListedDocument>.toResume(): ListedDocument? =
    firstOrNull()?.takeIf { it.state == DocumentState.Available }

/** Ceux dont le nom contient [searched] ; tous si rien n'est cherché. */
internal fun List<ListedDocument>.named(searched: String): List<ListedDocument> {
    val search = TextSearch(searched)
    return filter { search.isIn(it.recent.info.name.orEmpty()) }
}
