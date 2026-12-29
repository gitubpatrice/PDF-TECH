package com.pdftech.pdf_tech.ui.document

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.BackTopBar
import com.pdftech.pdf_tech.ui.common.DocumentActions
import com.pdftech.pdf_tech.ui.common.FavoriteToggle
import com.pdftech.pdf_tech.ui.common.ProblemCard
import com.pdftech.pdf_tech.ui.common.ScreenMessages
import com.pdftech.pdf_tech.ui.common.SectionTitle
import com.pdftech.pdf_tech.ui.common.ToolCard
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.common.openElsewhere
import com.pdftech.pdf_tech.ui.common.share
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Un document, et ce qu'on peut en faire (D-066, F1). La visionneuse prendra cette place, ses gestes deviendront son menu. */
@Composable
fun DocumentScreen(
    onOpenTool: (ToolCatalog, DocumentRef) -> Unit,
    onBack: () -> Unit,
    model: DocumentViewModel = hiltViewModel(),
    actions: DocumentActions = hiltViewModel(),
) {
    val details by model.details.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val info = details.info
    Scaffold(
        topBar = {
            BackTopBar(stringResource(R.string.document_title), onBack) {
                FavoriteToggle(details.isFavorite, onChange = { actions.favor(model.ref, it) })
            }
        },
        snackbarHost = { ScreenMessages(actions.message, actions::messageRead) },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(insets).padding(Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.gap),
        ) {
            val unknown = if (info == null && !details.isGone) R.string.document_loading else R.string.document_unnamed
            Text(info?.name ?: stringResource(unknown), style = MaterialTheme.typography.headlineSmall)
            info?.size?.let { Text(UiText.Size(it).resolve()) }
            if (details.isGone) ProblemCard(listOf(uiText(R.string.open_file_gone)))
            SectionTitle(stringResource(R.string.document_tools))
            ToolCatalog.entries.forEach { tool -> ToolCard(tool, onOpen = { onOpenTool(tool, model.ref) }) }
            OutlinedButton(onClick = { actions.handOver(model.ref, context::share) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_share))
            }
            OutlinedButton(onClick = { actions.handOver(model.ref, context::openElsewhere) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.document_open_elsewhere))
            }
        }
    }
}
