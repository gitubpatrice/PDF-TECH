package com.pdftech.pdf_tech.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.DocumentActions
import com.pdftech.pdf_tech.ui.common.ScreenMessages
import com.pdftech.pdf_tech.ui.common.ToolCatalog

/** Les deux onglets de l'accueil (D-066, D1). */
private enum class HomeTab(@param:StringRes val title: Int, val icon: ImageVector) {
    Documents(R.string.home_tab_documents, Icons.Outlined.Home),
    Tools(R.string.home_tab_tools, Icons.Outlined.Widgets),
}

/** Le premier écran : les documents, et ce qui attend une réponse ; les outils, dans l'autre onglet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenTool: (ToolCatalog) -> Unit,
    onOpenDocument: (DocumentRef) -> Unit,
    onOpenPlace: (Place) -> Unit,
    onOpenLegacy: () -> Unit,
    actions: DocumentActions = hiltViewModel(),
    storage: StorageViewModel = hiltViewModel(),
) {
    var shown by rememberSaveable { mutableStateOf(HomeTab.Documents) }
    LifecycleResumeEffect(storage) {
        storage.check()
        onPauseOrDispose {}
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }, actions = { HomeMenu(storage) }) },
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = tab == shown,
                        onClick = { shown = tab },
                        // Décorative : le titre est écrit dessous.
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.title)) },
                    )
                }
            }
        },
        snackbarHost = {
            Column {
                ScreenMessages(actions.message, actions::messageRead)
                ScreenMessages(storage.message, storage::messageRead)
            }
        },
    ) { insets ->
        val inside = Modifier.fillMaxSize().padding(insets)
        when (shown) {
            HomeTab.Documents -> DocumentsTab(actions, storage, onOpenDocument, onOpenPlace, onOpenLegacy, inside)
            HomeTab.Tools -> ToolsTab(onOpenTool, inside)
        }
    }
}
