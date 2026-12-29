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
import com.pdftech.pdf_tech.data.browse.Listing
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.BackTopBar
import com.pdftech.pdf_tech.ui.common.ChoiceCard
import com.pdftech.pdf_tech.ui.common.DocumentRow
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
) {
    val listing by model.listing.collectAsStateWithLifecycle()
    var searched by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(if (model.place == Place.Phone) FileOrder.Newest else FileOrder.Name) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    val allow = afterAskingSharedStorage(model::refresh)
    Scaffold(
        topBar = {
            BackTopBar(titleOf(model.place, listing), onBack) {
                if ((listing as? Listing.Found)?.documents.orEmpty().size > 1) OrderToggle(order, onChange = { order = it })
            }
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.gap),
        ) {
            when (val found = listing) {
                null -> note(R.string.browse_loading)
                Listing.Gone -> note(R.string.browse_gone)
                Listing.Closed -> note(R.string.browse_closed)
                Listing.PermissionNeeded -> {
                    note(R.string.browse_permission)
                    item { Button(onClick = allow) { Text(stringResource(R.string.action_allow)) } }
                }
                is Listing.Found -> {
                    if (found.isOnlyOurs) note(if (model.canSeeAll) R.string.browse_only_ours_yet else R.string.browse_only_ours)
                    item { SearchField(R.string.search_documents, searched, onSearch = { searched = it }) }
                    contents(found, searched, order, onOpenPlace) { ref ->
                        model.opened(ref)
                        onOpenDocument(ref)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.note(@StringRes text: Int) = item { Text(stringResource(text)) }

private fun LazyListScope.contents(
    found: Listing.Found,
    searched: String,
    order: FileOrder,
    onOpenPlace: (Place) -> Unit,
    onOpenDocument: (DocumentRef) -> Unit,
) {
    val folders = found.folders.shown(searched)
    val documents = found.documents.shown(searched, order)
    if (folders.isEmpty() && documents.isEmpty()) note(if (searched.isBlank()) R.string.browse_empty else R.string.search_nothing)
    items(folders, key = { it.place.toString() }) { folder ->
        val name = folder.name.ifEmpty { stringResource(R.string.folder_unnamed) }
        ChoiceCard(name, Icons.Outlined.Folder, onOpen = { onOpenPlace(folder.place) })
    }
    items(documents, key = { it.ref.toString() }) { document ->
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
    is Place.Disk, is Place.Tree -> (listing as? Listing.Found)?.name.orEmpty()
}
