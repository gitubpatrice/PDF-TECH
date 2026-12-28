package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import com.pdftech.pdf_tech.core.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ce que la 1.x laisse et qui ne sert plus à personne (D-065, D). Son stockage chiffré n'en est pas : la source de la reprise
 * reste, pour la version qui viendrait en corriger un défaut.
 */
@Singleton
class LegacyLeftovers @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val folders = LegacyFolders(context)
    private val copies = LegacyCopies(context)

    /** Des copies, peut-être en clair, d'un document protégé : elles s'effacent toujours, reprise réussie ou non. */
    suspend fun eraseExposed() = withContext(io) {
        folders.eraseDecrypted()
        context.cacheDir.listFiles { file -> EXPOSED.any(file.name::startsWith) }.orEmpty().forEach(File::eraseOrThrow)
    }

    /** Le reste, une fois la reprise faite. */
    suspend fun eraseUseless() = withContext(io) {
        copies.clear()
        folders.eraseUseless()
        if (preferencesFile(PLUGIN_KEY).exists()) {
            // La clé d'abord : son fichier dit seul qu'il reste quelque chose à faire.
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("${context.packageName}.$PLUGIN_ALIAS")
        }
        PREFERENCES.filter { preferencesFile(it).exists() }.forEach { name ->
            if (!context.deleteSharedPreferences(name)) throw IOException("préférences qui restent")
        }
    }

    private fun preferencesFile(name: String) = File(context.dataDir, "shared_prefs/$name.xml")

    private companion object {
        /** Les copies faites pour partager, les pages de l'OCR (`ocr_p1.png` jusqu'à la 1.7.2, puis un dossier) et son texte. */
        val EXPOSED = listOf("share_plus", "ocr_p", "ocr_session_", "texte_extrait")

        /** La clé de repli que le plugin de la 1.x créait à chaque ouverture, sans jamais s'en servir. */
        const val PLUGIN_KEY = "FlutterSecureKeyStorage"
        const val PLUGIN_ALIAS = "FlutterSecureStoragePluginKey"

        /** Les réglages en clair d'avant la 1.13.4, et la session Google. */
        val PREFERENCES = listOf("FlutterSharedPreferences", "com.google.android.gms.signin", PLUGIN_KEY)
    }
}
