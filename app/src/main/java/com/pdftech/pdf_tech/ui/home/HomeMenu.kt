package com.pdftech.pdf_tech.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.browse.FullAccess
import com.pdftech.pdf_tech.data.settings.ThemeChoice
import com.pdftech.pdf_tech.ui.common.ProblemCard

/** Ce qui ne sert pas tous les jours. */
@Composable
internal fun HomeMenu(storage: StorageViewModel, model: HomeMenuViewModel = hiltViewModel()) {
    var open by remember { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var granting by rememberSaveable { mutableStateOf(false) }
    val settings by model.settings.collectAsStateWithLifecycle()
    val isRefused by model.isRefused.collectAsStateWithLifecycle()
    val full by storage.fullAccess.collectAsStateWithLifecycle()
    val askFullAccess = askingFullAccess(storage)
    IconButton(onClick = { open = true }) {
        Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.home_menu))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.theme_title)) },
            onClick = {
                open = false
                choosing = true
            },
        )
        if (full != FullAccess.Unsupported) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.full_title)) },
                onClick = {
                    open = false
                    granting = true
                },
            )
        }
    }
    if (choosing) ThemeDialog(settings?.theme, isRefused, onChoose = model::choose, onClose = { choosing = false })
    if (granting) {
        FullAccessDialog(
            isOn = full == FullAccess.On,
            onAsk = askFullAccess,
            onTurnOff = storage::turnOff,
            onClose = { granting = false },
        )
    }
}

/** Le choix se voit aussitôt derrière la fenêtre, qui reste ouverte pour en changer. */
@Composable
private fun ThemeDialog(
    chosen: ThemeChoice?,
    isRefused: Boolean,
    onChoose: (ThemeChoice) -> Unit,
    onClose: () -> Unit,
) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.theme_title)) },
    text = {
        Column {
            Column(Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { ThemeRow(it, isChosen = it == chosen, onChoose = { onChoose(it) }) }
            }
            if (isRefused) ProblemCard(listOf(uiText(R.string.setting_not_written)))
        }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
)

/** Toute la ligne se touche, et TalkBack n'en lit qu'un seul bouton. */
@Composable
private fun ThemeRow(theme: ThemeChoice, isChosen: Boolean, onChoose: () -> Unit) = Row(
    modifier = Modifier
        .fillMaxWidth()
        .selectable(selected = isChosen, role = Role.RadioButton, onClick = onChoose)
        .minimumInteractiveComponentSize(),
    verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(selected = isChosen, onClick = null)
    Text(stringResource(theme.label))
}

@get:StringRes
private val ThemeChoice.label: Int
    get() = when (this) {
        ThemeChoice.System -> R.string.theme_system
        ThemeChoice.Light -> R.string.theme_light
        ThemeChoice.Dark -> R.string.theme_dark
    }
