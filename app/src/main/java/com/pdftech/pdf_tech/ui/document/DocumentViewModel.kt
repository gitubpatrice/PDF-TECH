package com.pdftech.pdf_tech.ui.document

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.engine.contract.InputProblem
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

    /** Ce qui empêche de l'ouvrir, s'il est prouvé. */
    val problem: InputProblem? = null,
)

/** L'écran d'un document (D-066, F1), celui que nomme sa route. */
@HiltViewModel
class DocumentViewModel @Inject constructor(saved: SavedStateHandle, documents: Documents, recents: RecentDocuments) : ViewModel() {
    val ref: DocumentRef = checkNotNull(saved.get<DocumentRef>(DOCUMENT_ARGUMENT)) { "un écran de document sans document" }

    /** Nulle tant que son fournisseur n'a pas répondu. */
    private val answer = MutableStateFlow<Answer?>(null)

    val details: StateFlow<DocumentDetails> = combine(answer, recents.documents) { now, listed ->
        val recent = listed?.find { it.ref == ref }
        // Muet, il laisse le nom que nos listes connaissent.
        val said = now?.info?.takeUnless(DocumentInfo::isSilent)
        DocumentDetails(said ?: recent?.info ?: now?.info, isFavorite = recent?.isFavorite == true, now?.problem)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DocumentDetails())

    init {
        viewModelScope.launch {
            val info = documents.describe(ref)
            answer.value = Answer(info, problem = if (info.isSilent) documents.problemOf(ref) else null)
        }
    }

    private class Answer(val info: DocumentInfo, val problem: InputProblem?)
}
