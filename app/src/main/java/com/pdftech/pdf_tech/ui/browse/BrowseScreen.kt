package com.pdftech.pdf_tech.ui.browse

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.browse.Listing
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.BackTopBar
import com.pdftech.pdf_tech.ui.common.ChoiceCard
import com.pdftech.pdf_tech.ui.common.DocumentActions
import com.pdftech.pdf_tech.ui.common.DocumentRow
import com.pdftech.pdf_tech.ui.common.ProblemCard
import com.pdftech.pdf_tech.ui.common.SearchField
import com.pdftech.pdf_tech.ui.common.afterAskingSharedStorage
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Les PDF et les dossiers d'un lieu, quel qu'il soit (D-069, 1). */
@Composable
fun BrowseScreen(
    onOpenDocument: (DocumentRef) -> Unit,
    onOpenPlace: (Place) -> Unit,
    onBack: () -> Unit,
    model: BrowseViewModel = hiltViewModel(),
    actions: DocumentActions = hiltViewModel(),
) {
    val shown by model.shown.collectAsStateWithLifecycle()
    var searched by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(model.firstOrder) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose { model.pause() }
    }
    LaunchedEffect(model, searched, order) { model.show(searched, order) }
    val files = shown
    val allow = afterAskingSharedStorage(model::refresh)
    Scaffold(
        topBar = {
            BackTopBar(titleOf(model.place, files?.listing), onBack) {
                if ((files?.listing as? Listing.Found)?.documents.orEmpty().size > 1) OrderToggle(order, onChange = { order = it })
            }
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.gap),
        ) {
            when (val listing = files?.listing) {
                null -> note(R.string.browse_loading)
                Listing.Gone -> problem(R.string.browse_gone)
                Listing.Closed -> problem(R.string.browse_closed)
                Listing.Failed -> problem(R.string.browse_failed)
                Listing.PermissionNeeded -> {
                    note(R.string.browse_permission)
                    item { Button(onClick = allow) { Text(stringResource(R.string.action_allow)) } }
                }
                is Listing.Found -> {
                    if (listing.isOnlyOurs) note(if (model.canSeeAll) R.string.browse_only_ours_yet else R.string.browse_only_ours)
                    item { SearchField(R.string.search_documents, searched, onSearch = { searched = it }) }
                    contents(files, onOpenPlace) { ref ->
                        actions.opened(ref)
                        onOpenDocument(ref)
                    }
                    when {
                        listing.isLoading -> note(R.string.browse_loading)
                        files.isEmpty -> note(if (searched.isBlank()) R.string.browse_empty else R.string.search_nothing)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.note(@StringRes text: Int) = item { Text(stringResource(text)) }

private fun LazyListScope.problem(@StringRes text: Int) = item { ProblemCard(listOf(uiText(text))) }

private fun LazyListScope.contents(shown: ShownFiles, onOpenPlace: (Place) -> Unit, onOpenDocument: (DocumentRef) -> Unit) {
    items(shown.folders, key = { it.place.toString() }) { folder ->
        val name = folder.name ?: stringResource(R.string.folder_unnamed)
        ChoiceCard(name, Icons.Outlined.Folder, onOpen = { onOpenPlace(folder.place) })
    }
    items(shown.documents, key = { it.ref.toString() }) { document ->
        DocumentRow(document.info, document.modifiedAt, onOpen = { onOpenDocument(document.ref) })
    }
}

/** L'ordre qu'un appui donnerait. */
@Composable
private fun OrderToggle(order: FileOrder, onChange: (FileOrder) -> Unit) = when (order) {
    FileOrder.Newest -> IconButton(onClick = { onChange(FileOrder.Name) }) {
        Icon(Icons.Outlined.SortByAlpha, contentDescription = stringResource(R.string.browse_sort_name))
    }
    FileOrder.Name -> IconButton(onClick = { onChange(FileOrder.Newest) }) {
        Icon(Icons.Outlined.Schedule, contentDescription = stringResource(R.string.browse_sort_date))
    }
}

@Composable
private fun titleOf(place: Place, listing: Listing?): String = when (place) {
    Place.Phone -> stringResource(R.string.files_phone)
    Place.Volumes -> stringResource(R.string.files_browse)
    is Place.Disk, is Place.Tree -> when (listing) {
        null -> ""
        is Listing.Found -> listing.name
        else -> null
    } ?: stringResource(R.string.folder_unnamed)
}
