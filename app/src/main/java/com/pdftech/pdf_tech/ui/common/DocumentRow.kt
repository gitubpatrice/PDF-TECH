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
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentState
import com.pdftech.pdf_tech.data.recents.ListedDocument
import java.time.Instant

/** Un document de nos listes, avec ce qui empêche de le rouvrir ; [gestures] à sa droite. */
@Composable
fun DocumentRow(document: ListedDocument, onOpen: () -> Unit, gestures: @Composable () -> Unit = {}) {
    val trouble = when (document.state) {
        DocumentState.Missing -> R.string.document_missing
        DocumentState.AccessLost -> R.string.document_access_lost
        DocumentState.Available, null -> null
    }
    DocumentRow(document.recent.info, document.recent.openedAt, onOpen, trouble?.let { stringResource(it) }, gestures)
}

/** Un document : son nom, sa taille et sa date, ou [trouble] à leur place. */
@Composable
fun DocumentRow(
    info: DocumentInfo,
    at: Instant?,
    onOpen: () -> Unit,
    trouble: String? = null,
    gestures: @Composable () -> Unit = {},
) = Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
    ListItem(
        headlineContent = { Text(nameOf(info), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            if (trouble == null) Text(detailsOf(info, at)) else Text(trouble, color = MaterialTheme.colorScheme.error)
        },
        // Décorative : le nom dit déjà le document.
        leadingContent = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null) },
        trailingContent = gestures,
    )
}

@Composable
fun nameOf(info: DocumentInfo): String = info.name ?: stringResource(R.string.document_unnamed)

/** Écrites par Android, dans la langue de l'appli (D-066, D6). */
@Composable
private fun detailsOf(info: DocumentInfo, at: Instant?): String {
    val date = at?.let { DateUtils.getRelativeTimeSpanString(it.toEpochMilli()).toString() }
    val size = info.size?.let { UiText.Size(it).resolve() }
    return if (date != null && size != null) stringResource(R.string.document_details, size, date) else (size ?: date).orEmpty()
}
