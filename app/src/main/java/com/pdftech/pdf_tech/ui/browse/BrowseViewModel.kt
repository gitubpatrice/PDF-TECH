package com.pdftech.pdf_tech.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.core.ComputeDispatcher
import com.pdftech.pdf_tech.data.browse.Browser
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.browse.Listing
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.browse.StorageAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sous quel nom l'écran des fichiers reçoit son lieu : l'argument de sa route. */
const val PLACE_ARGUMENT = "place"

/** Ce que contient le lieu que nomme la route (D-069, 1). */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val browser: Browser,
    private val recents: RecentDocuments,
    access: StorageAccess,
    @ComputeDispatcher compute: CoroutineDispatcher,
) : ViewModel() {
    val place: Place = checkNotNull(saved.get<Place>(PLACE_ARGUMENT)) { "un écran de fichiers sans lieu" }

    /** L'accès complet existe sur ce téléphone : à dire à qui ne voit que nos documents. */
    val canSeeAll: Boolean = access.full != FullAccess.Unsupported

    /** L'ordre de départ : dans un dossier, celui d'un explorateur. */
    val firstOrder: FileOrder = if (place == Place.Phone) FileOrder.Newest else FileOrder.Name

    private val found = MutableStateFlow<Listing?>(null)
    private val searched = MutableStateFlow("")
    private val order = MutableStateFlow(firstOrder)
    private var reading: Job? = null

    /** Nul tant que rien n'a été lu ; ensuite, la dernière réponse reste pendant qu'une autre se cherche. */
    val shown: StateFlow<ShownFiles?> = combine(found.filterNotNull(), searched, order, Listing::shown)
        .flowOn(compute)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Relit le lieu : des fichiers ont pu changer, ou une permission, pendant que l'écran n'était pas là. */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch { browser.watch(place).collect { found.value = it } }
    }

    /** L'écran n'est plus là : un fournisseur qui cherche encore ne se relit plus pour personne. */
    fun pause() {
        reading?.cancel()
    }

    /** Ce que l'utilisateur cherche, et l'ordre qu'il veut. */
    fun show(searched: String, order: FileOrder) {
        this.searched.value = searched
        this.order.value = order
    }

    /** [ref] s'ouvre : il passe en tête des récents. */
    fun opened(ref: DocumentRef) {
        viewModelScope.launch { recents.add(ref) }
    }
}
