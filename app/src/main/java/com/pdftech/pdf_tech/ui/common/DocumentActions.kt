package com.pdftech.pdf_tech.ui.common

import android.net.Uri
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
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

    fun favor(ref: DocumentRef, isFavorite: Boolean) = act {
        when (recents.favor(ref, isFavorite)) {
            FavoriteAnswer.Done -> null
            FavoriteAnswer.Full -> uiText(R.string.favorites_full, MAX_FAVORITES)
            FavoriteAnswer.NotKept -> uiText(R.string.favorite_not_kept)
        }
    }

    /** Oublie [ref] : le fichier, lui, ne bouge pas, et l'écran le dit. */
    fun forget(ref: DocumentRef) = act {
        uiText(if (recents.forget(ref)) R.string.recent_forgotten else R.string.recent_not_forgotten)
    }

    /**
     * Prête [ref] à une autre appli par [give], qui rend ce qui l'en empêche. Seul « introuvable » se dit d'avance : un document
     * reçu pour cette fois seulement se prête encore, et n'est à personne un autre jour. Prêté, [ref] entre dans les récents :
     * reçu, il n'y était pas encore (D-066, B6).
     */
    fun handOver(ref: DocumentRef, give: (Uri) -> UiText?) = act {
        val address = documents.lend(ref)
        when {
            states.of(listOf(ref))[ref] == DocumentState.Missing -> uiText(R.string.open_file_gone)
            address == null -> uiText(R.string.document_still_private)
            else -> give(address).also { refusal -> if (refusal == null) recents.add(ref) }
        }
    }

    private fun act(gesture: suspend () -> UiText?) {
        viewModelScope.launch { said.value = gesture() }
    }
}

/** Montre ce que [actions] a à dire, une fois. */
@Composable
fun ActionMessages(actions: DocumentActions) {
    val message by actions.message.collectAsStateWithLifecycle()
    val shown = remember { SnackbarHostState() }
    val text = message?.resolve()
    LaunchedEffect(text) {
        if (text != null) {
            shown.showSnackbar(text)
            actions.messageRead()
        }
    }
    SnackbarHost(shown)
}
