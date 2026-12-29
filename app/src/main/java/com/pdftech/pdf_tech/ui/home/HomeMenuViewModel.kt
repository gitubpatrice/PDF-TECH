package com.pdftech.pdf_tech.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.data.settings.AppSettings
import com.pdftech.pdf_tech.data.settings.SettingsStore
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Les réglages que porte le menu de l'accueil. */
@HiltViewModel
class HomeMenuViewModel @Inject constructor(private val store: SettingsStore) : ViewModel() {
    private val refused = MutableStateFlow(false)

    val settings: StateFlow<AppSettings?> = store.settings

    /** Le disque a refusé le dernier choix. */
    val isRefused: StateFlow<Boolean> = refused.asStateFlow()

    fun choose(theme: ThemeChoice) {
        viewModelScope.launch { refused.value = !store.choose(theme) }
    }
}
