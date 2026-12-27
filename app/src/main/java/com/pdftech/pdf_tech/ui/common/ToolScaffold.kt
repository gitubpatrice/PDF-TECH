package com.pdftech.pdf_tech.ui.common

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.ui.theme.Spacing

/**
 * L'écran de tous les outils (docs/03-ARCHITECTURE.md §8 ; D-063, F8) : le document, les réglages, ce que le travail
 * coûtera, sa progression, puis son résultat. Un outil n'apporte que ses [options] et ce que fait [onStart], qui reçoit le
 * suffixe de sa sortie.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScaffold(
    entry: ToolCatalog,
    tool: DocumentTool,
    onStart: (suffix: String) -> Unit,
    onBack: () -> Unit,
    options: @Composable ColumnScope.() -> Unit,
) {
    val state by tool.run.state.collectAsStateWithLifecycle()
    val working = state as? ToolState.Working
    val isWorking = working != null
    val suffix = stringResource(entry.suffix)
    var leaving by rememberSaveable { mutableStateOf(false) }
    // Ici, et non dans le panneau du résultat : l'appli morte pendant le sélecteur, ce panneau n'est plus là à son retour.
    val saveAs = rememberLauncherForActivityResult(CreateDocument(PDF_TYPE)) { uri -> uri?.let(tool::saveInto) }
    // Quitter abandonnerait le travail en route : l'écran le demande d'abord.
    val leave: () -> Unit = { if (isWorking) leaving = true else onBack() }
    BackHandler(enabled = isWorking, onBack = leave)
    // Le travail fini entre-temps, il n'y a plus rien à abandonner : la question ne doit pas revenir avec le suivant.
    if (!isWorking) SideEffect { leaving = false }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(entry.title)) },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(insets)
                .padding(Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.gap),
        ) {
            when (val now = state) {
                is ToolState.Ready -> Settings(entry, tool, now.problem, { onStart(suffix) }, options)
                is ToolState.Consent -> ConsentPanel(now, onAccept = tool.run::accept, onCancel = tool.run::cancel)
                is ToolState.Working -> WorkingPanel(now, onCancel = tool.run::cancel)
                is ToolState.Finished -> FinishedPanel(
                    state = now,
                    onRetry = { tool.run.save(Destination.AppFolder()) },
                    onSaveAs = { saveAs.launch(now.name) },
                    onRestart = tool.run::restart,
                )
            }
        }
    }
    if (leaving && working != null) LeaveDialog(working, onLeave = onBack, onStay = { leaving = false })
}

/** Le document, les réglages, et le mot de passe si l'essai précédent l'a réclamé ; le bouton n'apparaît qu'avec un document. */
@Composable
private fun Settings(
    entry: ToolCatalog,
    tool: DocumentTool,
    problem: ToolProblem?,
    onStart: () -> Unit,
    options: @Composable ColumnScope.() -> Unit,
) {
    val document by tool.document.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let(tool::choose) }
    val pick = { picker.launch(arrayOf(PDF_TYPE)) }
    val asked = remember(problem) { problem?.let(tool::passwordNeed)?.let(::PasswordEntry) }
    val ready = asked == null || asked.passwords != null
    val start = afterAskingSharedStorage {
        asked?.let { entry -> entry.passwords?.let { tool.unlock(it, entry.need) } }
        onStart()
    }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        problem?.let { ProblemCard(it.texts()) }
        val chosen = document
        if (chosen == null) {
            Button(onClick = pick, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.document_pick)) }
        } else {
            DocumentCard(chosen, onChange = pick)
            asked?.let { PasswordFields(it, onDone = { if (ready) start() }) }
            options()
            Button(onClick = start, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text(stringResource(entry.action)) }
        }
    }
}

@Composable
private fun LeaveDialog(work: ToolState.Working, onLeave: () -> Unit, onStay: () -> Unit) = AlertDialog(
    onDismissRequest = onStay,
    title = { Text(stringResource(R.string.leave_title)) },
    text = { Text(stringResource(work.leavingText)) },
    confirmButton = { TextButton(onClick = onLeave) { Text(stringResource(R.string.leave_stop)) } },
    dismissButton = { TextButton(onClick = onStay) { Text(stringResource(R.string.leave_stay)) } },
)
