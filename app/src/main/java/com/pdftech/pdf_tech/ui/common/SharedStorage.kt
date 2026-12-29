package com.pdftech.pdf_tech.ui.common

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Ce que demande le stockage partagé sous Android 8 et 9 : écrire dans Documents/, et montrer les fichiers du téléphone. Les deux
 * ensemble : Android 8.0 n'accorde que ce qui est demandé, et n'ouvre pas le stockage à qui peut l'écrire sans pouvoir le lire.
 */
internal val SHARED_STORAGE_PERMISSIONS =
    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

/** Sous Android 8 et 9 seulement : ensuite, MediaStore n'en demande pas. */
internal val needsSharedStoragePermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

/**
 * [action], précédée sous Android 8 et 9 de la demande du stockage partagé (D-063, E3 bis). Elle part quelle que soit la réponse :
 * refusée, un enregistrement échoue, et l'écran propose « Enregistrer sous… » ; une liste le dit, et redemande.
 */
@Composable
fun afterAskingSharedStorage(action: () -> Unit): () -> Unit {
    if (!needsSharedStoragePermission) return action
    val context = LocalContext.current
    // La réponse peut arriver après une recomposition : c'est l'action d'alors qui part.
    val latest by rememberUpdatedState(action)
    val request = rememberLauncherForActivityResult(RequestMultiplePermissions()) { latest() }
    return {
        val granted = SHARED_STORAGE_PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (granted) latest() else request.launch(SHARED_STORAGE_PERMISSIONS)
    }
}
