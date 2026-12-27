package com.pdftech.pdf_tech.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.data.outputs.InterruptedPublication
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** L'accueil : les outils, et ce qu'une mort de l'appli a laissé à moitié enregistré. */
@HiltViewModel
class HomeViewModel @Inject constructor(private val interrupted: InterruptedPublications) : ViewModel() {
    val publications: StateFlow<List<InterruptedPublication>> = interrupted.publications

    fun dismiss(id: String) {
        viewModelScope.launch { interrupted.dismiss(id) }
    }
}
