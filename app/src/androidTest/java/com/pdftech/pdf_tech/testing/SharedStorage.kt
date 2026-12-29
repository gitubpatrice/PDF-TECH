package com.pdftech.pdf_tech.testing

import android.content.ContentUris
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.ui.common.SHARED_STORAGE_PERMISSIONS
import java.io.File

/** Ce que l'utilisateur accorde à la première publication, sous Android 8 et 9 : ce que l'appli demande, et rien de plus. */
fun allowSharedStorage() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
    val app = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    SHARED_STORAGE_PERMISSIONS.forEach { shell("pm grant $app $it") }
}

/**
 * Un test qui a besoin de l'accès à tous les fichiers ([allowAllFiles]). Le retirer tue l'appli, donc le test : il reste, et
 * changerait ce que voient les autres. Ceux-ci se jouent donc à part, après eux (`appareils.sh`), ou un par un (le banc).
 */
@Target(AnnotationTarget.FUNCTION)
annotation class NeedsAllFiles

/** L'accès à tous les fichiers, tel qu'Android le donne. Sans objet sous Android 10. Seulement pour [NeedsAllFiles]. */
fun allowAllFiles() {
    allowSharedStorage()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val app = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    shell("appops set $app MANAGE_EXTERNAL_STORAGE allow")
}

/**
 * Ce que l'utilisateur trouve pour de vrai dans [folder], sous `Documents/`. Par le shell : Android 10 refuse à l'appli les
 * chemins du stockage partagé, même ceux de ses propres fichiers.
 */
class PublicFiles(private val folder: String) {
    @Suppress("DEPRECATION") // Le chemin réel, que l'utilisateur voit dans son explorateur.
    private val root = File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOCUMENTS).path

    val directory = File(root, folder)

    /** Les noms des fichiers de [folder], fichiers de travail compris. */
    fun names(): List<String> = shell("find $root -type f").lines()
        .filter { it.startsWith("$root/$folder/") }
        .map { it.removePrefix("$root/$folder/") }

    /** Le contenu de [name], tel que l'appli le relit. */
    fun read(name: String): ByteArray {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return File("$root/$folder", name).readBytes()
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val named = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        val id = checkNotNull(resolver.query(files(), arrayOf(MediaStore.MediaColumns._ID), named, arrayOf(name), null)).use {
            check(it.moveToFirst()) { "$name n'est pas publié" }
            it.getLong(0)
        }
        return checkNotNull(resolver.openInputStream(ContentUris.withAppendedId(files(), id))).use { it.readBytes() }
    }

    /**
     * Efface ce qu'un test y a laissé, les fichiers dont le nom commence par [startingWith], ou tout, dossier compris ; et leurs
     * lignes dans MediaStore, auxquelles les noms du test suivant se heurteraient.
     */
    fun clear(startingWith: String? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

            @Suppress("DEPRECATION") // Une seule colonne pour le dossier et le nom ; elle sert encore à choisir des lignes.
            val within = "${MediaStore.MediaColumns.DATA} LIKE ?"
            resolver.delete(files(), within, arrayOf("$root/$folder${startingWith?.let { "/$it" }.orEmpty()}%"))
        }
        eraseBehindMediaStore(startingWith)
    }

    /** Les fichiers seuls, comme un explorateur qui a accès à tout : MediaStore garde leurs lignes. */
    fun eraseBehindMediaStore(startingWith: String? = null) {
        // Le shell d'un test coupe sur les espaces, sans guillemets : le motif les remplace par « ? ».
        val pattern = "$root/$folder".replace(' ', '?') + if (startingWith == null) "*" else "/$startingWith*"
        // L'étoile d'Android 8 s'arrête aux barres : un motif par étage, le contenu avant son dossier.
        shell("find $root -depth ( -path $pattern -o -path $pattern/* -o -path $pattern/*/* ) -delete")
    }

    private fun files() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
}

/** Ce que rend la commande [command], jouée sous l'identité du shell. */
internal fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
}
