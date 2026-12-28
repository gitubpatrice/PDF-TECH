package com.pdftech.pdf_tech.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.outputs.InterruptedPublication
import com.pdftech.pdf_tech.data.outputs.SuspendedReplacement
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Les outils du catalogue, sous ce qui attend une réponse ou une lecture : remplacements et publications coupés,
 * documents de la 1.x. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenTool: (ToolCatalog) -> Unit, onOpenLegacy: () -> Unit, model: HomeViewModel = hiltViewModel()) {
    val interrupted by model.publications.collectAsStateWithLifecycle()
    val suspended by model.suspended.collectAsStateWithLifecycle()
    val answers by model.answers.collectAsStateWithLifecycle()
    val legacy by model.legacyOffer.collectAsStateWithLifecycle()
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.gap),
        ) {
            items(suspended, key = SuspendedReplacement::id) { replacement ->
                val id = replacement.id
                val actions = RescueActions({ model.restore(id) }, { model.save(id, it) }, { model.delete(id) })
                RescueCard(replacement, answers[id], actions)
            }
            items(interrupted, key = InterruptedPublication::id) { InterruptedCard(it, onRead = { model.dismiss(it.id) }) }
            // Déjà proposés, ils passent après les outils.
            legacy?.takeIf { !it.isPostponed }?.let { item { LegacyOfferCard(it, onOpenLegacy, model::postponeLegacy) } }
            items(ToolCatalog.entries, key = ToolCatalog::name) { ToolCard(it, onOpen = { onOpenTool(it) }) }
            legacy?.takeIf { it.isPostponed }?.let { item { LegacyOfferCard(it, onOpenLegacy, model::postponeLegacy) } }
        }
    }
}

@Composable
private fun ToolCard(tool: ToolCatalog, onOpen: () -> Unit) = Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
    ListItem(
        headlineContent = { Text(stringResource(tool.title)) },
        supportingContent = { Text(stringResource(tool.summary)) },
        // Décorative : le titre dit déjà l'outil.
        leadingContent = { Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
    )
}

/** Ce qui est enregistré, et ce qui est peut-être tronqué : l'utilisateur seul peut en juger, et décider. */
@Composable
private fun InterruptedCard(publication: InterruptedPublication, onRead: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        Text(stringResource(R.string.interrupted_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.interrupted_count, publication.published, publication.expected))
        if (publication.incomplete.isNotEmpty()) {
            Text(stringResource(R.string.interrupted_incomplete, publication.incomplete.joinToString()))
        }
        TextButton(onClick = onRead, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_understood))
        }
    }
}
