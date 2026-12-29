package com.pdftech.pdf_tech.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R

// Ce que montrent à la fois l'accueil, l'écran d'un document et celui des fichiers.

/** Un chemin que l'écran propose : un outil, un dossier, une liste. */
@Composable
fun ChoiceCard(title: String, icon: ImageVector, onOpen: () -> Unit, summary: String? = null) =
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = summary?.let { { Text(it) } },
            // Décorative : le titre dit déjà où l'on va.
            leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        )
    }

/** Un outil du catalogue, à ouvrir. */
@Composable
fun ToolCard(tool: ToolCatalog, onOpen: () -> Unit) =
    ChoiceCard(stringResource(tool.title), tool.icon, onOpen, summary = stringResource(tool.summary))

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
