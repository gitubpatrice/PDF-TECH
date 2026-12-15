package com.pdftech.pdf_tech.engine.measure

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.document.PushedCorpus
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * Comment l'entrée d'une mesure lui arrive (D-061, E3.4, précisions de conception, point 3) ; [way] est le premier
 * segment de son adresse chez [CorpusProvider], nul pour [DIRECT].
 */
internal enum class Delivery(val way: String?) {
    /** Le processus de mesure ouvre le fichier lui-même. */
    DIRECT(null),

    /** [CorpusProvider] donne le descripteur du fichier, comme un fournisseur local. */
    PROVIDED_FILE("fichier"),

    /** [CorpusProvider] diffuse le fichier dans un tube, comme un fournisseur en ligne. */
    PROVIDED_PIPE("tube"),
    ;

    /** [name], du corpus poussé, livré ainsi, en lecture seule ; [file] est ce fichier, pour [DIRECT]. */
    fun open(context: Context, name: String, file: File): ParcelFileDescriptor = when (way) {
        null -> ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        else -> checkNotNull(context.contentResolver.openFileDescriptor(CorpusProvider.uri(context, way, name), "r")) {
            "aucun descripteur du fournisseur pour $name"
        }
    }
}

/**
 * Le fournisseur du corpus poussé (D-061, E3.4, précisions de conception, point 2), dans son processus, `:provider`,
 * non exporté : l'entrée d'une mesure vient d'un autre processus, comme en production, d'une autre appli.
 * - `fichier/<nom>` donne le descripteur du fichier, en lecture seule ;
 * - `tube/<nom>` donne la lecture d'un tube fiable. Un fil y écrit le fichier par morceaux de [CHUNK_BYTES], puis le
 *   ferme, ou le ferme avec une erreur s'il échoue (`checkError`, docs/03-ARCHITECTURE.md §6).
 *
 * Il ne sert que le corpus poussé ([PushedCorpus]) : un nom qui en sort, par `..` ou par un lien, est refusé.
 */
internal class CorpusProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("lecture seule")
        val way = uri.pathSegments.firstOrNull()
        val file = served(uri.pathSegments.drop(1).joinToString("/"))
        return when (Delivery.entries.firstOrNull { it.way != null && it.way == way }) {
            Delivery.PROVIDED_FILE -> ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            Delivery.PROVIDED_PIPE -> streamed(file)
            else -> throw FileNotFoundException("livraison inconnue : $way")
        }
    }

    /** [name] du corpus poussé, s'il y est, en fichier ordinaire. */
    private fun served(name: String): File {
        val external = checkNotNull(context?.getExternalFilesDir(null)) { "stockage externe absent" }
        val roots = listOf(PushedCorpus.realFolderIn(external), PushedCorpus.measureFolderIn(external))
            .map(File::getCanonicalFile)
        val file = PushedCorpus.fileIn(external, name)?.canonicalFile
        if (file == null || roots.none { file.startsWith(it) } || !file.isFile) {
            throw FileNotFoundException("hors du corpus poussé : $name")
        }
        return file
    }

    /** La lecture d'un tube fiable, que [file] remplit depuis un fil du fournisseur. */
    private fun streamed(file: File): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        thread(name = "diffusion") {
            val failure = runCatching {
                FileInputStream(file).use { it.copyTo(FileOutputStream(write.fileDescriptor), CHUNK_BYTES) }
            }.exceptionOrNull()
            // Le lecteur parti (une annulation, un refus), la fermeture peut échouer à son tour : personne ne l'attend.
            runCatching { if (failure == null) write.close() else write.closeWithError(failure.javaClass.name) }
        }
        return read
    }

    override fun getType(uri: Uri): String? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private const val CHUNK_BYTES = 64 * 1024

        /** L'adresse de [name], du corpus poussé, livré par [way]. */
        fun uri(context: Context, way: String, name: String): Uri = Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority("${context.packageName}.corpus")
            .appendPath(way)
            .apply { name.split('/').forEach(::appendPath) }
            .build()
    }
}
