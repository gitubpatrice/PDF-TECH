package com.pdftech.pdf_tech.ui.legacy

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.ui.common.ConfirmDialog
import com.pdftech.pdf_tech.ui.common.afterAskingSharedStorage
import com.pdftech.pdf_tech.ui.theme.Spacing

/** La question que pose la carte avant d'agir. */
private enum class Question { None, MoveDecrypted, Delete }

/** Un document de la 1.x. [enabled] : aucun travail n'est en cours. */
@Composable
internal fun LegacyDocumentCard(document: LegacyDocument, enabled: Boolean, actions: LegacyActions) {
    var question by rememberSaveable { mutableStateOf(Question.None) }
    val move = afterAskingSharedStorage { actions.move(document) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(Spacing.gap)) {
            Text(document.name, style = MaterialTheme.typography.titleMedium)
            Text(detailOf(document), style = MaterialTheme.typography.bodySmall)
            if (document.isDecrypted) Text(stringResource(R.string.legacy_decrypted), Modifier.padding(top = Spacing.gap))
            Row(Modifier.align(Alignment.End), Arrangement.spacedBy(Spacing.gap)) {
                TextButton(onClick = { question = Question.Delete }, enabled = enabled) {
                    Text(stringResource(R.string.action_delete))
                }
                TextButton(
                    onClick = { if (document.isDecrypted) question = Question.MoveDecrypted else move() },
                    enabled = enabled,
                ) { Text(stringResource(R.string.legacy_move)) }
            }
        }
    }
    val close = { question = Question.None }
    when (question) {
        Question.None -> Unit
        Question.MoveDecrypted -> ConfirmDialog(
            title = stringResource(R.string.legacy_decrypted_title),
            text = stringResource(R.string.legacy_decrypted_text),
            confirm = stringResource(R.string.legacy_move),
            onConfirm = {
                close()
                move()
            },
            onDismiss = close,
        )
        Question.Delete -> ConfirmDialog(
            title = stringResource(R.string.legacy_delete_title, document.name),
            text = stringResource(R.string.legacy_delete_text),
            confirm = stringResource(R.string.action_delete),
            onConfirm = {
                close()
                actions.delete(document)
            },
            onDismiss = close,
        )
    }
}

/** Sa taille et sa date : les noms que donnait la 1.x se ressemblent tous. */
@Composable
private fun detailOf(document: LegacyDocument): String {
    val format = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH
    val date = DateUtils.formatDateTime(LocalContext.current, document.writtenAt.toEpochMilli(), format)
    return stringResource(R.string.document_details, UiText.Size(document.sizeBytes).resolve(), date)
}
