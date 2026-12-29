package com.pdftech.pdf_tech.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.browse.Place
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Où chercher un PDF sans le sélecteur de documents (D-066, D2 et E) ; en peu de place : les documents viennent dessous. */
@Composable
internal fun FileWays(
    storage: StorageViewModel,
    onOpenPlace: (Place) -> Unit,
) = FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.gap)) {
    val full by storage.fullAccess.collectAsStateWithLifecycle()
    val folder by storage.folder.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        if (tree != null) onOpenPlace(storage.choose(tree)) else storage.nothingChosen()
    }
    Way(stringResource(R.string.files_phone), Icons.Outlined.PhoneAndroid, onOpen = { onOpenPlace(Place.Phone) })
    if (full == FullAccess.On) {
        Way(stringResource(R.string.files_browse), Icons.Outlined.Storage, onOpen = { onOpenPlace(Place.Volumes) })
    }
    Way(stringResource(R.string.files_folder), Icons.Outlined.CreateNewFolder, onOpen = { picker.launch(Place.Tree.START) })
    folder?.let { last ->
        Way(
            title = last.name ?: stringResource(R.string.folder_unnamed),
            icon = Icons.Outlined.Folder,
            onOpen = { onOpenPlace(Place.Tree(last.ref.uri)) },
            about = stringResource(R.string.files_folder_last),
        )
    }
}

/** [about] dit de [title], à TalkBack, ce que l'icône montre ; nul si elle ne fait que décorer. */
@Composable
private fun Way(title: String, icon: ImageVector, onOpen: () -> Unit, about: String? = null) = AssistChip(
    onClick = onOpen,
    label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = { Icon(icon, contentDescription = about, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
)
