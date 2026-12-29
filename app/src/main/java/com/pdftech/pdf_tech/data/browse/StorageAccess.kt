package com.pdftech.pdf_tech.data.browse

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.pdftech.pdf_tech.data.settings.SettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** L'accès à tous les fichiers, facultatif (D-066, E4). */
enum class FullAccess {
    /** Android 10 : l'obtenir changerait le stockage de toute l'appli. */
    Unsupported,
    Off,
    On,

    /** L'utilisateur l'a voulu, et Android ne le permet plus. */
    Withdrawn,
}

/** Ce qu'Android laisse lire à l'appli, quoi que dise le réglage. */
private fun Context.canReadStorage(): Boolean = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
    Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> false
    else -> checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

/** Ce que l'appli peut lire du stockage : le réglage ET la permission, relue à chaque fois par [permitted] (D-069, 4). */
class StorageAccess internal constructor(
    private val context: Context,
    private val settings: SettingsStore,
    private val permitted: () -> Boolean,
) {
    @Inject
    constructor(@ApplicationContext context: Context, settings: SettingsStore) : this(context, settings, context::canReadStorage)

    val isPermitted: Boolean get() = permitted()

    /**
     * Attend que le réglage soit lu : au lancement, l'accès passerait pour éteint. Pas plus de [SETTINGS_MILLIS] : un disque qui
     * les refuse ne doit pas figer l'écran (D-070, 5).
     */
    suspend fun awaitSettings() {
        withTimeoutOrNull(SETTINGS_MILLIS) { settings.settings.filterNotNull().first() }
    }

    val full: FullAccess
        get() = when {
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> FullAccess.Unsupported
            settings.settings.value?.fullStorage != true -> FullAccess.Off
            isPermitted -> FullAccess.On
            else -> FullAccess.Withdrawn
        }

    /**
     * Les pages d'Android où l'accorder, la meilleure d'abord : la nôtre, qui manque à certains Samsung, puis la liste de toutes
     * les applis, puis les détails de celle-ci. Depuis Android 11 ; avant, une fenêtre de permission suffit.
     */
    fun settingsPages(): List<Intent> {
        val ourselves = Uri.fromParts("package", context.packageName, null)
        return buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, ourselves))
                add(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ourselves))
        }
    }

    private companion object {
        const val SETTINGS_MILLIS = 2_000L
    }
}
