package com.pdftech.pdf_tech.ui.common

import android.text.format.DateUtils
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
) = RowCard(
    onOpen = onOpen,
    icon = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null) },
    title = { Text(nameOf(info), maxLines = 2, overflow = TextOverflow.Ellipsis) },
    details = {
        if (trouble == null) Text(detailsOf(info, at)) else Text(trouble, color = MaterialTheme.colorScheme.error)
    },
    gestures = gestures,
)

@Composable
fun nameOf(info: DocumentInfo): String = info.name ?: stringResource(R.string.document_unnamed)

/** Le même, tant que son fournisseur n'a pas répondu compris : [info] est nul. */
@Composable
fun titleOf(info: DocumentInfo?): String = if (info == null) stringResource(R.string.document_loading) else nameOf(info)

/** Écrites par Android, dans la langue de l'appli (D-066, D6). */
@Composable
private fun detailsOf(info: DocumentInfo, at: Instant?): String {
    val date = at?.let { DateUtils.getRelativeTimeSpanString(it.toEpochMilli()).toString() }
    val size = info.size?.let { UiText.Size(it).resolve() }
    return if (date != null && size != null) stringResource(R.string.document_details, size, date) else (size ?: date).orEmpty()
}

/**
 * L'étoile d'un document ; TalkBack dit « coché » ou non, le nom du geste ne change donc pas. [of] le nomme, dans une liste où
 * chaque document a la sienne.
 */
@Composable
fun FavoriteToggle(isFavorite: Boolean, onChange: (Boolean) -> Unit, of: String? = null) =
    IconToggleButton(checked = isFavorite, onCheckedChange = onChange) {
        val said = if (of == null) stringResource(R.string.document_favorite) else stringResource(R.string.document_favorite_named, of)
        Icon(if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder, contentDescription = said)
    }
