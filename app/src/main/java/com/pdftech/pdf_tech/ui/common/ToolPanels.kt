package com.pdftech.pdf_tech.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Le document choisi, tel que son fournisseur le décrit ; [onChange] en choisit un autre. */
@Composable
internal fun DocumentCard(document: ChosenDocument, onChange: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Row(Modifier.padding(Spacing.gap), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val unknown = if (document.info == null) R.string.document_loading else R.string.document_unnamed
            val name = document.info?.name ?: stringResource(unknown)
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            document.info?.size?.let { Text(UiText.Size(it).resolve(), style = MaterialTheme.typography.bodySmall) }
        }
        TextButton(onClick = onChange) { Text(stringResource(R.string.document_change)) }
    }
}

/** Ce qui n'a pas marché, annoncé par TalkBack dès qu'il paraît. */
@Composable
internal fun ProblemCard(texts: List<UiText>) = Card(
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ),
) {
    Column(Modifier.padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        texts.forEach { Text(it.resolve()) }
    }
}

/** Ce que le travail coûtera : les conséquences à accepter, puis les avis. */
@Composable
internal fun ConsentPanel(state: ToolState.Consent, onAccept: () -> Unit, onCancel: () -> Unit) {
    Title(stringResource(R.string.consent_title))
    if (state.changed) Text(stringResource(R.string.consent_changed))
    state.terms.consequences.map(Consequence::text).forEach { Text(it.resolve()) }
    state.terms.notices.map(Notice::text).forEach { Text(it.resolve()) }
    Button(onClick = onAccept, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_continue)) }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
}

@Composable
internal fun WorkingPanel(state: ToolState.Working, onCancel: () -> Unit) {
    Title(
        stringResource(
            when (state) {
                ToolState.Checking -> R.string.state_checking
                is ToolState.Running -> R.string.state_running
                ToolState.Publishing -> R.string.state_publishing
                ToolState.Cancelling -> R.string.state_cancelling
            },
        ),
    )
    val progress = (state as? ToolState.Running)?.progress?.takeIf { it.total > 0 }
    if (progress == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
    }
    OutlinedButton(onClick = onCancel, enabled = state != ToolState.Cancelling, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_cancel))
    }
}

/** La sortie est faite : où elle est, ce qui a pu manquer, et ce qu'on peut en faire. */
@Composable
internal fun FinishedPanel(
    state: ToolState.Finished,
    onOpen: (DocumentRef) -> Unit,
    onRetry: () -> Unit,
    onSaveAs: () -> Unit,
    onRestart: () -> Unit,
) {
    val problem = state.problemTexts()
    if (problem.isNotEmpty()) ProblemCard(problem)
    state.saved?.let { SavedFiles(it, onOpen) }
    if (state.saved == null) {
        Button(onClick = afterAskingSharedStorage(onRetry), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_retry))
        }
    }
    OutlinedButton(onClick = onSaveAs, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_save_as)) }
    TextButton(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_back_to_settings))
    }
}

@Composable
private fun SavedFiles(saved: Saved, onOpen: (DocumentRef) -> Unit) {
    val context = LocalContext.current
    var isGone by remember(saved) { mutableStateOf(false) }
    val file = saved.files.first()
    Title(stringResource(R.string.saved_title))
    Text(file.name, style = MaterialTheme.typography.bodyLarge)
    if (saved.destination is Destination.AppFolder) Text(stringResource(R.string.saved_in_app_folder))
    if (isGone) ProblemCard(listOf(uiText(R.string.open_file_gone)))
    Button(onClick = { onOpen(file.ref) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_open))
    }
    // Notre sortie : seule une disparue, supprimée depuis dans une autre appli, ne se prête plus.
    OutlinedButton(onClick = { isGone = !context.share(file.uri) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_share))
    }
}

/** Le titre d'un état : un repère de navigation, annoncé quand il change. */
@Composable
private fun Title(text: String) = Text(
    text,
    modifier = Modifier.semantics {
        heading()
        liveRegion = LiveRegionMode.Polite
    },
    style = MaterialTheme.typography.titleLarge,
)
