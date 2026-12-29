package com.pdftech.pdf_tech.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.core.holds
import com.pdftech.pdf_tech.data.browse.Browser
import com.pdftech.pdf_tech.data.browse.FoundDocument
import com.pdftech.pdf_tech.data.browse.FoundFolder
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.browse.Listing
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.browse.StorageAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.Collator
import java.time.Instant
import javax.inject.Inject

/** Sous quel nom l'écran des fichiers reçoit son lieu : l'argument de sa route. */
const val PLACE_ARGUMENT = "place"

/** L'ordre des documents ; les dossiers, eux, se suivent toujours par leur nom. */
enum class FileOrder { Newest, Name }

/** Ce que contient le lieu que nomme la route (D-069, 1). */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val browser: Browser,
    private val recents: RecentDocuments,
    access: StorageAccess,
) : ViewModel() {
    val place: Place = checkNotNull(saved.get<Place>(PLACE_ARGUMENT)) { "un écran de fichiers sans lieu" }

    /** L'accès complet existe sur ce téléphone : à dire à qui ne voit que nos documents. */
    val canSeeAll: Boolean = access.full != FullAccess.Unsupported

    private val found = MutableStateFlow<Listing?>(null)
    private var reading: Job? = null

    /** Nul tant que rien n'a été lu ; ensuite, la dernière réponse reste pendant qu'une autre se cherche. */
    val listing: StateFlow<Listing?> = found.asStateFlow()

    /** Relit le lieu : des fichiers ont pu changer, ou une permission, pendant que l'écran n'était pas là. */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch { found.value = browser.list(place) }
    }

    /** [ref] s'ouvre : il passe en tête des récents. */
    fun opened(ref: DocumentRef) {
        viewModelScope.launch { recents.add(ref) }
    }
}

/** Ceux dont le nom contient [searched] ; tous si rien n'est cherché. */
internal fun List<FoundFolder>.shown(searched: String): List<FoundFolder> =
    filter { it.name.holds(searched) }.sortedWith(compareBy(Collator.getInstance(), FoundFolder::name))

internal fun List<FoundDocument>.shown(searched: String, order: FileOrder): List<FoundDocument> {
    val named = filter { it.info.name.orEmpty().holds(searched) }
    return when (order) {
        FileOrder.Newest -> named.sortedByDescending { it.modifiedAt ?: Instant.MIN }
        FileOrder.Name -> named.sortedWith(compareBy(Collator.getInstance()) { it.info.name.orEmpty() })
    }
}
