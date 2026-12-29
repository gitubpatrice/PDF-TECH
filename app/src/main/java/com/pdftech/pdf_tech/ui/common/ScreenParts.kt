package com.pdftech.pdf_tech.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import kotlinx.coroutines.flow.StateFlow

// Ce que tous les écrans ont en commun.

/** La barre d'un écran d'où l'on revient. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, gestures: @Composable () -> Unit = {}) = TopAppBar(
    title = { Text(title) },
    navigationIcon = {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
        }
    },
    actions = { gestures() },
)

/** Le titre d'une partie d'écran, un repère de navigation pour TalkBack. */
@Composable
fun SectionTitle(text: String) =
    Text(text, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)

/** Montre ce que [messages] a à dire, une fois ; [onRead] l'efface. */
@Composable
fun ScreenMessages(messages: StateFlow<UiText?>, onRead: () -> Unit) {
    val message by messages.collectAsStateWithLifecycle()
    val shown = remember { SnackbarHostState() }
    val text = message?.resolve()
    LaunchedEffect(text) {
        if (text != null) {
            shown.showSnackbar(text)
            onRead()
        }
    }
    SnackbarHost(shown)
}

/** Une question posée avant un geste qu'un seul appui ne doit pas faire : [confirm] le fait, [dismiss] y renonce. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismiss: String = stringResource(R.string.action_cancel),
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
)
