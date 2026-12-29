package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Les permissions durables de l'appli sur les documents des autres, et qui les tient : une opération en cours ([hold]), un
 * document récent ou le dossier confié ([keep]). Une seule classe les prend et les rend à Android, sinon la fin d'une
 * publication retirerait celle d'un récent (D-066, C3). Au mieux : un fournisseur peut n'en donner aucune.
 *
 * Tant que les récents n'ont pas été lus, aucune ne se rend : on ne sait pas encore ce qu'ils tiennent.
 */
@Singleton
class DocumentAccess @Inject constructor(@ApplicationContext context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    /** Combien d'opérations tiennent chacune. */
    private val holders = mutableMapOf<Uri, Int>()

    /** Celles des récents et du dossier confié ; nul tant qu'ils n'ont pas été lus. */
    private var kept: Set<Uri>? = null

    /**
     * Tient [document] jusqu'à [letGo], et rend sa permission durable, si elle peut l'être ([durableAmong]). Tout ce qui est
     * offert se prend, même s'il en tenait déjà une part : un récent en lecture seule que l'on remplace.
     */
    @Synchronized
    fun hold(document: Uri) {
        val granted = grantOf(document)
        holders[granted] = (holders[granted] ?: 0) + 1
        // Android refuse tout si l'une des deux n'est pas offerte.
        attempt { resolver.takePersistableUriPermission(granted, READ_AND_WRITE) } ||
            attempt { resolver.takePersistableUriPermission(granted, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Ceux de [documents] que l'appli pourra relire un autre jour. */
    fun durableAmong(documents: Collection<Uri>): Set<Uri> {
        val readable = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(mutableSetOf()) { it.uri }
        return documents.filterTo(mutableSetOf()) { grantOf(it) in readable }
    }

    /**
     * Une opération qui tenait [document] n'en a plus besoin. Qui veut le garder le tient avant ce moment : jusqu'à Android 10,
     * une permission rendue ne se reprend pas.
     */
    @Synchronized
    fun letGo(document: Uri) {
        val granted = grantOf(document)
        val left = (holders[granted] ?: 0) - 1
        if (left > 0) holders[granted] = left else holders -= granted
        giveBackIfFree(granted)
    }

    /** Les récents et le dossier confié sont maintenant [refs] : ce qui n'y est plus lâche sa permission. */
    @Synchronized
    fun keep(refs: Collection<DocumentRef>) {
        val dropped = kept.orEmpty()
        kept = refs.filterIsInstance<DocumentRef.Provider>().mapTo(mutableSetOf()) { grantOf(it.address) }
        dropped.forEach(::giveBackIfFree)
    }

    /**
     * Rend toutes celles que rien ne tient : prises juste avant une mort, personne ne les nomme, et leur nombre est compté.
     * Seulement une fois tenus les documents qu'une vie précédente a laissés en route.
     */
    @Synchronized
    fun giveBackForgotten() = resolver.persistedUriPermissions.forEach { giveBackIfFree(it.uri) }

    private fun giveBackIfFree(granted: Uri) {
        val recents = kept ?: return
        if (granted !in holders && granted !in recents) {
            attempt { resolver.releasePersistableUriPermission(granted, READ_AND_WRITE) }
        }
    }

    /** L'adresse sur laquelle porte la permission de [document] : pour celui d'un dossier choisi, le dossier (D-066, E3). */
    private fun grantOf(document: Uri): Uri = if (DocumentsContract.isTreeUri(document)) {
        DocumentsContract.buildTreeDocumentUri(document.authority, DocumentsContract.getTreeDocumentId(document))
    } else {
        document
    }

    private fun attempt(call: () -> Unit): Boolean = try {
        call()
        true
    } catch (expected: SecurityException) {
        false
    }

    private companion object {
        const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
