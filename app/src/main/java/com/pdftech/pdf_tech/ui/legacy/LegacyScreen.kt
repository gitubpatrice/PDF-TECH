package com.pdftech.pdf_tech.ui.legacy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.ui.common.BackTopBar
import com.pdftech.pdf_tech.ui.common.ProblemCard
import com.pdftech.pdf_tech.ui.common.afterAskingSharedStorage
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Ce que l'écran montre : les documents, nuls tant qu'ils ne sont pas trouvés, le travail en cours, et le dernier bilan. */
internal data class LegacyState(
    val documents: List<LegacyDocument>?,
    val progress: LegacyProgress? = null,
    val report: LegacyReport = LegacyReport(),
)

/** Ce que l'utilisateur peut demander. */
internal class LegacyActions(
    val moveAll: () -> Unit,
    val stop: () -> Unit,
    val move: (LegacyDocument) -> Unit,
    val delete: (LegacyDocument) -> Unit,
)

/** Les documents que la 1.x gardait dans l'espace privé de l'appli, à sortir ou à supprimer (D-065, E2). */
@Composable
fun LegacyScreen(onBack: () -> Unit, model: LegacyViewModel = hiltViewModel()) {
    val documents by model.documents.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val report by model.report.collectAsStateWithLifecycle()
    val actions = LegacyActions(model::moveAll, model::stop, model::move, model::delete)
    Scaffold(topBar = { BackTopBar(stringResource(R.string.legacy_title), onBack) }) { insets ->
        LegacyContent(LegacyState(documents, progress, report), actions, Modifier.padding(insets))
    }
}

@Composable
internal fun LegacyContent(state: LegacyState, actions: LegacyActions, modifier: Modifier = Modifier) = LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(Spacing.screen),
    verticalArrangement = Arrangement.spacedBy(Spacing.gap),
) {
    val documents = state.documents.orEmpty()
    val isIdle = state.progress == null
    val about = if (state.documents?.isEmpty() == true) R.string.legacy_none else R.string.legacy_explained
    item { Text(stringResource(about)) }
    if (state.report.done.isNotEmpty()) item { DoneCard(state.report) }
    if (state.report.problem.isNotEmpty()) item { ProblemCard(state.report.problem) }
    state.progress?.let { item { ProgressCard(it, actions.stop) } }
    if (isIdle && documents.any { !it.isDecrypted }) item { MoveAllButton(actions.moveAll) }
    items(documents, key = LegacyDocument::id) { LegacyDocumentCard(it, isIdle, actions) }
}

@Composable
private fun MoveAllButton(onMoveAll: () -> Unit) =
    Button(onClick = afterAskingSharedStorage(onMoveAll), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.legacy_move_all))
    }

/** Annoncée par TalkBack dès qu'elle paraît, comme [ProblemCard]. */
@Composable
private fun DoneCard(report: LegacyReport) =
    Card(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(Spacing.gap)) { report.done.forEach { Text(it.resolve()) } }
    }

@Composable
private fun ProgressCard(progress: LegacyProgress, onStop: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        Text(stringResource(R.string.legacy_progress, progress.done, progress.total))
        LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.leave_stop)) }
    }
}
