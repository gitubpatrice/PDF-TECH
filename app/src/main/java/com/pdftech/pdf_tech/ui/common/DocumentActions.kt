package com.pdftech.pdf_tech.ui.common

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.files.DocumentStates
import com.pdftech.pdf_tech.data.files.Documents
import com.pdftech.pdf_tech.data.recents.FavoriteAnswer
import com.pdftech.pdf_tech.data.recents.MAX_FAVORITES
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Ce qui se fait d'un document sans le traiter (D-066, D3) : le même geste dans nos listes et sur son écran. */
@HiltViewModel
class DocumentActions @Inject constructor(
    private val recents: RecentDocuments,
    private val states: DocumentStates,
    private val documents: Documents,
) : ViewModel() {
    private val said = MutableStateFlow<UiText?>(null)

    /** Ce que le dernier geste a donné, s'il faut le dire ; nul une fois lu. */
    val message: StateFlow<UiText?> = said.asStateFlow()

    fun messageRead() {
        said.value = null
    }

    /** [ref] s'ouvre : il passe en tête des récents. Ce que l'écran a encore à dire reste. */
    fun opened(ref: DocumentRef) {
        viewModelScope.launch { recents.add(ref) }
    }

    fun favor(ref: DocumentRef, isFavorite: Boolean) = act {
        when (recents.favor(ref, isFavorite)) {
            FavoriteAnswer.Done -> null
            FavoriteAnswer.Full -> uiText(R.string.favorites_full, MAX_FAVORITES)
            FavoriteAnswer.NotKept -> uiText(R.string.favorite_not_kept)
            FavoriteAnswer.NotWritten -> uiText(R.string.recents_not_written)
        }
    }

    /** Oublie [ref] : le fichier, lui, ne bouge pas, et l'écran le dit. */
    fun forget(ref: DocumentRef) = act {
        uiText(if (recents.forget(ref)) R.string.recent_forgotten else R.string.recents_not_written)
    }

    /**
     * Prête [ref] à une autre appli par [give], qui dit si Android l'a permis. D'avance se disent « introuvable », et le fichier que
     * nous ne lisons plus : son destinataire ne lirait rien, sans le dire. Un document reçu pour cette fois seulement, lui, se
     * prête encore, et n'est à personne un autre jour. Prêté, [ref] entre dans les récents : reçu, il n'y était pas encore
     * (D-066, B6 ; D-070, 8).
     */
    fun handOver(ref: DocumentRef, give: (Uri) -> Boolean) = act {
        val state = states.of(ref)
        val address = documents.lend(ref)
        when {
            state == DocumentState.Missing -> uiText(R.string.open_file_gone)
            state == DocumentState.AccessLost && ref is DocumentRef.Local -> uiText(R.string.input_access_lost)
            address == null -> uiText(R.string.document_still_private)
            !give(address) -> uiText(R.string.input_access_lost)
            else -> null.also { recents.add(ref) }
        }
    }

    private fun act(gesture: suspend () -> UiText?) {
        viewModelScope.launch { said.value = gesture() }
    }
}
