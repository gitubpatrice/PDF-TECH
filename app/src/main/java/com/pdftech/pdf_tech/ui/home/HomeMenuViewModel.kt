package com.pdftech.pdf_tech.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.data.settings.AppSettings
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Les réglages que porte le menu de l'accueil. */
@HiltViewModel
class HomeMenuViewModel @Inject constructor(private val store: SettingsStore) : ViewModel() {
    val settings: StateFlow<AppSettings?> = store.settings

    fun choose(theme: ThemeChoice) {
        viewModelScope.launch { store.choose(theme) }
    }
}
