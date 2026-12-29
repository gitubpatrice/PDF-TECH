package com.pdftech.pdf_tech.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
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
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.legacy.LegacyOffer
import com.pdftech.pdf_tech.data.recents.ListedDocument
import com.pdftech.pdf_tech.ui.common.DocumentActions
import com.pdftech.pdf_tech.ui.common.DocumentRow
import com.pdftech.pdf_tech.ui.common.SearchField
import com.pdftech.pdf_tech.ui.common.SectionTitle
import com.pdftech.pdf_tech.ui.theme.Spacing

/** L'accueil, de haut en bas (D-066, D2) : ce qui attend une réponse, où ouvrir un PDF, le dernier document, favoris, récents. */
@Composable
internal fun DocumentsTab(
    actions: DocumentActions,
    storage: StorageViewModel,
    onOpenDocument: (DocumentRef) -> Unit,
    onOpenPlace: (Place) -> Unit,
    onOpenLegacy: () -> Unit,
    modifier: Modifier,
    pending: HomeViewModel = hiltViewModel(),
    model: RecentsViewModel = hiltViewModel(),
) {
    val waiting = waitingFor(pending)
    val documents by model.documents.collectAsStateWithLifecycle()
    var searched by rememberSaveable { mutableStateOf("") }
    val open = { ref: DocumentRef ->
        actions.opened(ref)
        onOpenDocument(ref)
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let { open(DocumentRef.Provider(it)) } }
    LifecycleResumeEffect(model) {
        model.check()
        onPauseOrDispose {}
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(Spacing.screen),
        verticalArrangement = Arrangement.spacedBy(Spacing.gap),
    ) {
        questions(waiting, pending)
        legacyOffer(waiting.legacy?.takeIf { !it.isPostponed }, onOpenLegacy, pending::postponeLegacy)
        item {
            Button(onClick = { picker.launch(arrayOf(PDF_TYPE)) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.home_open))
            }
        }
        item { FileWays(storage, onOpenPlace) }
        documents?.let { listed ->
            if (listed.isEmpty()) {
                item { Text(stringResource(R.string.home_empty)) }
            } else {
                item { SearchField(R.string.search_documents, searched, onSearch = { searched = it }) }
                shelves(listed, searched, actions, open)
            }
        }
        // Déjà proposés, ils passent après le reste.
        legacyOffer(waiting.legacy?.takeIf { it.isPostponed }, onOpenLegacy, pending::postponeLegacy)
    }
}

/** Les listes, réduites à ce que l'utilisateur cherche ; « Reprendre » ne se montre que s'il ne cherche rien. */
private fun LazyListScope.shelves(
    listed: List<ListedDocument>,
    searched: String,
    actions: DocumentActions,
    open: (DocumentRef) -> Unit,
) {
    val found = listed.named(searched)
    val (favorites, others) = found.partition { it.recent.isFavorite }
    if (searched.isBlank()) shelf(R.string.home_resume, listOfNotNull(listed.toResume()), actions, open)
    if (found.isEmpty()) item { Text(stringResource(R.string.search_nothing)) }
    shelf(R.string.home_favorites, favorites, actions, open)
    shelf(R.string.home_recents, others, actions, open)
}

private fun LazyListScope.shelf(
    title: Int,
    documents: List<ListedDocument>,
    actions: DocumentActions,
    open: (DocumentRef) -> Unit,
) {
    if (documents.isEmpty()) return
    item(key = title) { SectionTitle(stringResource(title)) }
    // Un même document peut être à reprendre et dans sa liste.
    items(documents, key = { "$title ${it.recent.ref}" }) { document ->
        DocumentRow(document, onOpen = { open(document.recent.ref) }) { RecentGestures(document.recent, actions) }
    }
}

private fun LazyListScope.legacyOffer(offer: LegacyOffer?, onSee: () -> Unit, onLater: () -> Unit) {
    if (offer != null) item { LegacyOfferCard(offer, onSee, onLater) }
}
