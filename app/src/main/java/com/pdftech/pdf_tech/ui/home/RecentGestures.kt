package com.pdftech.pdf_tech.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.recents.RecentDocument
import com.pdftech.pdf_tech.ui.common.DocumentActions
import com.pdftech.pdf_tech.ui.common.FavoriteToggle
import com.pdftech.pdf_tech.ui.common.nameOf
import com.pdftech.pdf_tech.ui.common.share

/** Les gestes d'un document de l'accueil (D-066, D3) : son étoile, et un menu qui porte son nom pour TalkBack. */
@Composable
internal fun RecentGestures(recent: RecentDocument, actions: DocumentActions) = Row {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }

    fun choose(gesture: () -> Unit) {
        open = false
        gesture()
    }
    FavoriteToggle(recent.isFavorite, onChange = { actions.favor(recent.ref, it) }, of = nameOf(recent.info))
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.document_more, nameOf(recent.info)))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_share)) },
                onClick = { choose { actions.handOver(recent.ref, context::share) } },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.recent_forget)) },
                onClick = { choose { actions.forget(recent.ref) } },
            )
        }
    }
}
