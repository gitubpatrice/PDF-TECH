package com.pdftech.pdf_tech.ui.document

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Ce que l'écran sait de son document. */
data class DocumentDetails(
    /** Nul tant que son fournisseur n'a pas répondu, et que nos listes n'en savent rien. */
    val info: DocumentInfo? = null,
    val isFavorite: Boolean = false,

    /** Son fournisseur a répondu, et n'en dit plus rien. */
    val isGone: Boolean = false,
)

/** L'écran d'un document (D-066, F1), celui que nomme sa route. */
@HiltViewModel
class DocumentViewModel @Inject constructor(saved: SavedStateHandle, documents: Documents, recents: RecentDocuments) : ViewModel() {
    val ref: DocumentRef = checkNotNull(saved.get<DocumentRef>(DOCUMENT_ARGUMENT)) { "un écran de document sans document" }

    private val described = MutableStateFlow<DocumentInfo?>(null)

    val details: StateFlow<DocumentDetails> = combine(described, recents.documents) { now, listed ->
        val recent = listed?.find { it.ref == ref }
        val isGone = now != null && now.name == null && now.size == null
        DocumentDetails(info = if (isGone) recent?.info else now ?: recent?.info, isFavorite = recent?.isFavorite == true, isGone)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DocumentDetails())

    init {
        viewModelScope.launch { described.value = documents.describe(ref) }
    }
}
