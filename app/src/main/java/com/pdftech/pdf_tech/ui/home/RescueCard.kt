package com.pdftech.pdf_tech.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.outputs.SuspendedReplacement
import com.pdftech.pdf_tech.ui.common.ProblemCard
import com.pdftech.pdf_tech.ui.theme.Spacing

/**
 * Un document dont le remplacement ne s'est pas fini (D-063, E5.3) : lui seul sait si ce qu'il contient est une écriture
 * coupée, ou un travail fait depuis. La copie d'avant ne part qu'avec sa réponse.
 */
@Composable
internal fun RescueCard(replacement: SuspendedReplacement, answer: RescueAnswer?, actions: RescueActions) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val name = replacement.name
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
            Text(stringResource(R.string.rescue_title), style = MaterialTheme.typography.titleMedium)
            Text(if (name != null) stringResource(R.string.rescue_text, name) else stringResource(R.string.rescue_text_unknown))
            if (!answer?.problem.isNullOrEmpty()) ProblemCard(answer.problem)
            if (answer?.busy == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            Answers(name, enabled = answer?.busy != true, actions, onDelete = { deleting = true })
        }
    }
    if (deleting) {
        DeleteDialog(
            onDelete = {
                deleting = false
                actions.delete()
            },
            onKeep = { deleting = false },
        )
    }
}

/** Les trois réponses ; sans [name], le journal est illisible : on ne sait plus où remettre l'original. */
@Composable
private fun Answers(name: String?, enabled: Boolean, actions: RescueActions, onDelete: () -> Unit) {
    val saveAs = rememberLauncherForActivityResult(CreateDocument(PDF_TYPE)) { uri -> uri?.let(actions.save) }
    val proposed = name ?: stringResource(R.string.rescue_unknown_name)
    if (name != null) {
        Button(onClick = actions.restore, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.rescue_restore))
        }
    }
    OutlinedButton(onClick = { saveAs.launch(proposed) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.rescue_save))
    }
    TextButton(onClick = onDelete, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.rescue_delete))
    }
}

/** C'est peut-être le seul exemplaire : un appui ne suffit pas. */
@Composable
private fun DeleteDialog(onDelete: () -> Unit, onKeep: () -> Unit) = AlertDialog(
    onDismissRequest = onKeep,
    title = { Text(stringResource(R.string.rescue_delete_title)) },
    text = { Text(stringResource(R.string.rescue_delete_text)) },
    confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.rescue_delete_confirm)) } },
    dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.action_cancel)) } },
)
