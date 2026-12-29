package com.pdftech.pdf_tech.ui.common

import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.recents.ListedDocument
import com.pdftech.pdf_tech.data.recents.RecentDocument

/** Un document de nos listes : son nom, sa taille et sa date, ou ce qui empêche de le rouvrir ; [gestures] à sa droite. */
@Composable
fun DocumentRow(document: ListedDocument, onOpen: () -> Unit, gestures: @Composable () -> Unit = {}) =
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        val recent = document.recent
        ListItem(
            headlineContent = { Text(nameOf(recent), maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                when (document.state) {
                    DocumentState.Missing -> Lost(stringResource(R.string.document_missing))
                    DocumentState.AccessLost -> Lost(stringResource(R.string.document_access_lost))
                    DocumentState.Available, null -> Text(detailsOf(recent))
                }
            },
            // Décorative : le nom dit déjà le document.
            leadingContent = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null) },
            trailingContent = gestures,
        )
    }

@Composable
private fun Lost(why: String) = Text(why, color = MaterialTheme.colorScheme.error)

@Composable
fun nameOf(recent: RecentDocument): String = recent.info.name ?: stringResource(R.string.document_unnamed)

/** Écrites par Android, dans la langue de l'appli (D-066, D6). */
@Composable
private fun detailsOf(recent: RecentDocument): String {
    val opened = DateUtils.getRelativeTimeSpanString(recent.openedAt.toEpochMilli()).toString()
    val size = recent.info.size ?: return opened
    return stringResource(R.string.document_details, UiText.Size(size).resolve(), opened)
}
