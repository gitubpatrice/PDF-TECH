package com.pdftech.pdf_tech.ui.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.ui.common.ConfirmDialog
import com.pdftech.pdf_tech.ui.common.SHARED_STORAGE_PERMISSIONS

/**
 * Demande à Android l'accès à tous les fichiers, que lui seul accorde (D-069, 5) : avant Android 11, par une fenêtre de
 * permission ; ensuite, par une page des réglages. À garder à l'écran tant que la réponse peut arriver.
 */
@Composable
internal fun askingFullAccess(storage: StorageViewModel): () -> Unit {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        val request = rememberLauncherForActivityResult(RequestMultiplePermissions()) { storage.answered() }
        return { request.launch(SHARED_STORAGE_PERMISSIONS) }
    }
    val page = rememberLauncherForActivityResult(StartActivityForResult()) { storage.answered() }
    return { storage.settingsPages.firstOrNull(page::opens) }
}

/** Ce que donne l'accès complet, avant de le demander, ou de l'éteindre. */
@Composable
internal fun FullAccessDialog(isOn: Boolean, onAsk: () -> Unit, onTurnOff: () -> Unit, onClose: () -> Unit) = ConfirmDialog(
    title = stringResource(R.string.full_title),
    text = stringResource(R.string.full_text),
    confirm = stringResource(if (isOn) R.string.full_off else R.string.action_allow),
    onConfirm = {
        onClose()
        if (isOn) onTurnOff() else onAsk()
    },
    onDismiss = onClose,
)

/** Faux si ce téléphone n'a pas cette page. */
private fun ManagedActivityResultLauncher<Intent, ActivityResult>.opens(page: Intent): Boolean = try {
    launch(page)
    true
} catch (expected: ActivityNotFoundException) {
    false
}
