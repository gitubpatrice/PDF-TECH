package com.pdftech.pdf_tech.testing

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.data.files.PDF_TYPE
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SCAN_SECONDS = 20L

/** Des sorties de l'appli, publiées pour de vrai dans un dossier à elles, sous `Documents/PDF Tech/`. */
class OwnOutputs(private val context: Context) {
    private val folder = "essai-${System.nanoTime()}"
    private val onDisk = PublicFiles("PDF Tech/$folder")

    val directory: File get() = onDisk.directory

    /** Publie [name], et rend l'adresse que les récents en garderaient. */
    fun publish(name: String): DocumentRef {
        allowSharedStorage()
        val source = File.createTempFile("sortie", null, context.cacheDir).apply { writeText("%PDF-1.4") }
        val published = PublishTargets(context, newClaims(context), {})
            .open(Destination.AppFolder(folder), count = 1, CancellationSignal())
            .create(name, PDF_TYPE)
            .apply { write(source) }
            .finish()
        source.delete()
        val ref = published.ref
        if (ref is DocumentRef.Local) scan(context, File(ref.path))
        return ref
    }

    fun clear() = onDisk.clear()
}

/**
 * Un PDF qu'une autre appli a mis dans les téléchargements. Android 8 et 9 ne retiennent pas de qui il est : l'appli l'écrit alors
 * elle-même.
 */
class StrangerFile(private val context: Context, private val documents: FickleDocuments) {
    @Suppress("DEPRECATION") // Le chemin réel, que l'accès complet permet de lire.
    private val file =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "D'un autre ${System.nanoTime()}.pdf")
    private var shared: Uri? = null

    fun put(content: ByteArray): File {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            shared = documents.shared(file.name, content)
        } else {
            file.writeBytes(content)
            scan(context, file)
        }
        return file
    }

    fun clear() {
        shared?.let(documents::unshare)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && file.delete()) scan(context, file)
    }
}

/** Le catalogue d'Android apprend ce que [file] est devenu. */
internal fun scan(context: Context, file: File) {
    val scanned = CountDownLatch(1)
    MediaScannerConnection.scanFile(context, arrayOf(file.path), null) { _, _ -> scanned.countDown() }
    check(scanned.await(SCAN_SECONDS, TimeUnit.SECONDS)) { "$file n'est pas catalogué" }
}
