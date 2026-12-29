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
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R

// Ce que l'accueil et l'écran d'un document montrent tous les deux.

/** Un outil du catalogue, à ouvrir. */
@Composable
fun ToolCard(tool: ToolCatalog, onOpen: () -> Unit) = Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
    ListItem(
        headlineContent = { Text(stringResource(tool.title)) },
        supportingContent = { Text(stringResource(tool.summary)) },
        // Décorative : le titre dit déjà l'outil.
        leadingContent = { Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
    )
}

/** L'étoile d'un document ; TalkBack dit « coché » ou non, le nom du geste ne change donc pas. */
@Composable
fun FavoriteToggle(isFavorite: Boolean, onChange: (Boolean) -> Unit) = IconToggleButton(checked = isFavorite, onCheckedChange = onChange) {
    Icon(if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder, contentDescription = stringResource(R.string.document_favorite))
}
