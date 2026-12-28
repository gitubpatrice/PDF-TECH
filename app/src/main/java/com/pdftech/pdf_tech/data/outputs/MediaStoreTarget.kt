package com.pdftech.pdf_tech.data.outputs

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.pdftech.pdf_tech.data.files.FileNames
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDateTime

/**
 * [folder], sous le stockage partagé, par MediaStore (D-063, E2) : sans permission, depuis Android 10. Une ligne en attente
 * (`IS_PENDING`) est invisible des autres applis tant que sa copie n'est pas finie ; celles qu'une mort a laissées se
 * retrouvent au démarrage ([pendingRows]).
 *
 * Un nom pris reçoit « (1) » de MediaStore, qui renonce après une trentaine par une `IllegalStateException` : le nom reçoit
 * alors la date, une fois. Android 10 choisit le nom à l'insertion, Android 11 et la suite quand la ligne se montre. Le nom
 * publié est relu, jamais supposé.
 *
 * Un fichier effacé derrière le dos de MediaStore, par un explorateur qui a accès à tout, y laisse sa ligne : le nom paraît
 * libre, puis se heurte à elle, et la publication échoue. La sortie prend alors le nom daté ([hasGhost]). La ligne reste : un
 * fichier qui ne s'ouvre pas maintenant n'est pas toujours effacé, et la supprimer l'emporterait.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class MediaStoreTarget(
    private val resolver: ContentResolver,
    private val packageName: String,
    private val folder: String,
    private val cancellation: CancellationSignal,
    private val now: () -> LocalDateTime,
) : PublishTarget {
    /** Nos lignes dans [folder] avant cette publication, par nom : relues une fois pour toutes ses sorties. */
    private val before: Map<String, Uri> by lazy(::rowsInFolder)

    override fun create(name: String, mimeType: String): Draft {
        val free = if (hasGhost(name)) FileNames.dated(name, now()) else name
        return Row(underAFreeName(free) { insert(it, mimeType) }, free)
    }

    /** Une de nos lignes sans fichier, que [name] pourrait heurter, lui ou l'un de ses numéros. */
    private fun hasGhost(name: String): Boolean =
        FileNames.candidates(name, now()).mapNotNull(before::get).any { !hasFile(it) }

    private fun hasFile(row: Uri): Boolean = try {
        resolver.openFileDescriptor(row, "r")?.close()
        true
    } catch (expected: FileNotFoundException) {
        false
    }

    private fun rowsInFolder(): Map<String, Uri> {
        val ours = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?"
        val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns._ID)
        return resolver.query(COLLECTION, columns, ours, arrayOf("$folder/", packageName), null)?.use { rows ->
            generateSequence { if (rows.moveToNext()) rows.getString(0) to rowOf(rows.getLong(1)) else null }.toMap()
        }.orEmpty()
    }

    /** [action] sous [name], ou sous le nom daté si MediaStore ne trouve plus de numéro libre. */
    private fun <T> underAFreeName(name: String, action: (String) -> T): T = try {
        action(name)
    } catch (expected: IllegalStateException) {
        action(FileNames.dated(name, now()))
    }

    private fun insert(name: String, mimeType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(COLLECTION, values) ?: throw IOException("MediaStore ne crée pas la ligne")
    }

    private inner class Row(private val uri: Uri, override val name: String) : Draft {
        override fun write(source: File) {
            val descriptor = resolver.openFileDescriptor(uri, "w") ?: throw FileNotFoundException("ligne sans fichier")
            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { target ->
                source.copyInto(target, cancellation)
                target.fd.sync()
            }
        }

        override fun finish(): PublishedFile {
            val shown = underAFreeName(name) { free ->
                val visible = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                    if (free != name) put(MediaStore.MediaColumns.DISPLAY_NAME, free)
                }
                resolver.update(uri, visible, null, null)
            }
            if (shown != 1) throw IOException("ligne disparue avant d'être montrée")
            return PublishedFile(uri, displayName() ?: name)
        }

        override fun remove(): Boolean = remove(resolver, uri)

        private fun displayName(): String? =
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { row ->
                if (row.moveToFirst()) row.getString(0) else null
            }
    }

    companion object {
        /** Tous les fichiers du volume principal : `Documents/` n'a pas de collection à lui. */
        private val COLLECTION: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        private fun rowOf(id: Long): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY, id)

        /**
         * Supprime la ligne [row] et son fichier. Android 10 n'efface le fichier que d'une image, d'un son, d'une vidéo ou d'un
         * téléchargement (`MediaProvider.delete`) : un PDF retiré resterait sur le disque. La ligne se dit donc image, juste
         * avant de disparaître.
         */
        fun remove(resolver: ContentResolver, row: Uri): Boolean {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                val image = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                resolver.update(row, ContentValues().apply { put(MediaStore.Files.FileColumns.MEDIA_TYPE, image) }, null, null)
            }
            return resolver.delete(row, null, null) == 1
        }

        /** Nos lignes en attente, qu'une requête ordinaire ne montre pas : le reste d'une publication coupée par une mort. */
        fun pendingRows(resolver: ContentResolver, packageName: String): List<Uri> {
            val ours = "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?"
            val id = arrayOf(MediaStore.MediaColumns._ID)
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, ours)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(packageName))
                }
                resolver.query(COLLECTION, id, pending, null)
            } else {
                @Suppress("DEPRECATION") // Le seul moyen sous Android 10 ; [QUERY_ARG_MATCH_PENDING] vient avec Android 11.
                resolver.query(MediaStore.setIncludePending(COLLECTION), id, ours, arrayOf(packageName), null)
            }
            return cursor?.use { rows ->
                generateSequence { if (rows.moveToNext()) rows.getLong(0) else null }
                    .map(::rowOf)
                    .toList()
            }.orEmpty()
        }
    }
}
