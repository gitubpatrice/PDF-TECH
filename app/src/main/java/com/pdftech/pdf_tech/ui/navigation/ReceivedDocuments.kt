package com.pdftech.pdf_tech.ui.navigation

import android.net.Uri
import android.os.Parcelable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.Documents
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.parcelize.Parcelize
import javax.inject.Inject

/** Un document reçu d'une autre appli. [isAtLaunch] : c'est pour lui que l'appli s'est ouverte, l'accueil n'a servi à rien. */
@Parcelize
data class ReceivedDocument(val ref: DocumentRef.Provider, val isAtLaunch: Boolean) : Parcelable

/** Le document reçu, gardé jusqu'à ce que la navigation l'ait ouvert, une rotation ou une mort de l'appli comprises (D-068, 3). */
@HiltViewModel
class ReceivedDocuments @Inject constructor(private val saved: SavedStateHandle, private val documents: Documents) : ViewModel() {
    val waiting: StateFlow<ReceivedDocument?> = saved.getStateFlow(WAITING, null)

    /** Ce qui n'est pas un document d'une autre appli est ignoré. */
    fun receive(address: Uri?, isAtLaunch: Boolean) {
        val ref = address?.let(documents::received) ?: return
        saved[WAITING] = ReceivedDocument(ref, isAtLaunch)
    }

    fun opened() {
        saved[WAITING] = null
    }

    private companion object {
        const val WAITING = "received"
    }
}
