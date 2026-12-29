package com.pdftech.pdf_tech.data.files

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/** Un volume où l'utilisateur range ses fichiers : le stockage du téléphone, une carte SD. */
data class SharedVolume(val directory: File, val name: String, val isPrimary: Boolean)

private const val OWN_FOLDER = "/Android/data/"
private val READABLE = setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)

/** Ce qu'Android ferme aux autres applis, sur chaque volume : les données de chacune. */
private val RESERVED = listOf("Android/data", "Android/obb")

/** Les volumes branchés, celui du téléphone d'abord. Repris de Read Files Tech (`StorageVolumes`). */
internal fun Context.sharedVolumes(): List<SharedVolume> {
    val manager = getSystemService(StorageManager::class.java)
    // Avant Android 11, un volume ne dit pas son dossier : on y remonte depuis celui de l'appli.
    val directories = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        manager.storageVolumes.mapNotNull { it.directory }
    } else {
        getExternalFilesDirs(null).filterNotNull()
            .filter { OWN_FOLDER in it.path }
            .map { File(it.path.substringBefore(OWN_FOLDER)) }
    }
    return directories
        .mapNotNull { directory -> manager.getStorageVolume(directory)?.let { directory to it } }
        .filter { (_, volume) -> volume.state in READABLE }
        .map { (directory, volume) -> SharedVolume(directory.canonicalFile, volume.getDescription(this), volume.isPrimary) }
        .sortedByDescending(SharedVolume::isPrimary)
}

/**
 * Vrai si [file] est de ceux que l'utilisateur range : sur un de ces volumes, hors de ce qu'Android réserve à chaque appli. La
 * seule borne de ce que l'explorateur montre et de ce que l'appli prête (D-069, 7).
 */
internal fun List<SharedVolume>.holds(file: File): Boolean {
    val path = file.canonicalPath
    val volume = map { it.directory.path }.firstOrNull { path.isIn(it) } ?: return false
    val inside = path.drop(volume.length + 1)
    return RESERVED.none { inside.isIn(it) }
}

/** Sans tenir compte de la casse : ces volumes n'en tiennent pas compte non plus. */
private fun String.isIn(folder: String): Boolean = equals(folder, ignoreCase = true) || startsWith("$folder/", ignoreCase = true)
