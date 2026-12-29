package com.pdftech.pdf_tech.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource

// Une ligne qui s'ouvre, et ce qu'elle montre.

/** Une ligne à ouvrir, dans sa carte. [icon] est décorative : [title] dit déjà ce qui s'ouvre. */
@Composable
internal fun RowCard(
    onOpen: () -> Unit,
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    details: (@Composable () -> Unit)? = null,
    gestures: (@Composable () -> Unit)? = null,
) = Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
    ListItem(
        headlineContent = title,
        supportingContent = details,
        leadingContent = icon,
        trailingContent = gestures,
        // D'elle-même, la ligne se peint de la couleur de l'écran, et la carte ne se voit plus.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/** Un chemin que l'écran propose : un outil, un dossier, une liste. */
@Composable
fun ChoiceCard(title: String, icon: ImageVector, onOpen: () -> Unit, summary: String? = null) = RowCard(
    onOpen = onOpen,
    icon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
    title = { Text(title) },
    details = summary?.let { { Text(it) } },
)

/** Un outil du catalogue, à ouvrir. */
@Composable
fun ToolCard(tool: ToolCatalog, onOpen: () -> Unit) =
    ChoiceCard(stringResource(tool.title), tool.icon, onOpen, summary = stringResource(tool.summary))
