package com.pdftech.pdf_tech.ui.home

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.browse.StorageAccess
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.recents.ChosenFolder
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.settings.SettingsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Les fichiers du téléphone, vus de l'accueil : l'accès complet, et le dernier dossier confié (D-066, E). */
@HiltViewModel
class StorageViewModel @Inject constructor(
    private val access: StorageAccess,
    private val settings: SettingsStore,
    private val recents: RecentDocuments,
) : ViewModel() {
    private val full = MutableStateFlow(FullAccess.Off)
    private val said = MutableStateFlow<UiText?>(null)

    val fullAccess: StateFlow<FullAccess> = full.asStateFlow()
    val folder: StateFlow<ChosenFolder?> = recents.folder

    /** Ce que le dernier changement d'accès a donné, s'il faut le dire ; nul une fois lu. */
    val message: StateFlow<UiText?> = said.asStateFlow()

    /** Les pages d'Android où accorder l'accès complet, la meilleure d'abord. */
    val settingsPages: List<Intent> get() = access.settingsPages()

    fun messageRead() {
        said.value = null
    }

    /** Relit la permission : l'utilisateur revient peut-être des réglages d'Android. Retirée, cela se dit une fois. */
    fun check() {
        viewModelScope.launch {
            access.awaitSettings()
            if (access.full == FullAccess.Withdrawn) turn(isOn = false, uiText(R.string.full_withdrawn))
            full.value = access.full
        }
    }

    /** Android a répondu : l'accès ne s'allume que s'il l'a donné. */
    fun answered() {
        viewModelScope.launch {
            if (access.isPermitted) turn(isOn = true) else said.value = uiText(R.string.full_refused)
        }
    }

    fun turnOff() {
        viewModelScope.launch { turn(isOn = false) }
    }

    /** L'utilisateur confie le dossier [tree] : il s'ouvre tout de suite, et se retient. */
    fun choose(tree: Uri): Place {
        val folder = Place.Tree.chosen(tree)
        viewModelScope.launch { recents.choose(DocumentRef.Provider(folder.uri)) }
        return folder
    }

    /** Depuis Android 11, le sélecteur de dossiers refuse Download et tout le stockage, sans dire quoi faire (D-066, E2). */
    fun nothingChosen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        said.value = uiText(if (access.full == FullAccess.On) R.string.files_folder_limits_browse else R.string.files_folder_limits)
    }

    /** Change le réglage, puis dit [then] ; ou, si le disque le refuse, que rien n'a changé. */
    private suspend fun turn(isOn: Boolean, then: UiText? = null) {
        val isWritten = settings.chooseFullStorage(isOn)
        if (isWritten) settings.awaitWritten()
        full.value = access.full
        val message = if (isWritten) then else uiText(R.string.setting_not_written)
        if (message != null) said.value = message
    }
}
