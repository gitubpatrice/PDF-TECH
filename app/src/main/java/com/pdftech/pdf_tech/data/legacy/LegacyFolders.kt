package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import java.io.File
import java.time.Instant

/** Un document que la 1.x gardait là où l'appli seule va : un fichier, ou un dossier d'images, qui n'en fait qu'un. */
data class LegacyDocument(
    val name: String,
    val sizeBytes: Long,
    val writtenAt: Instant,

    /** En clair, alors que l'original a un mot de passe : il ne sort pas sans que l'utilisateur l'ait voulu (D-065, C5). */
    val isDecrypted: Boolean,

    /** Le fichier, ou le dossier. */
    internal val source: File,
    internal val files: List<File>,
) {
    /** Le distingue des autres, même homonymes. */
    val id: String get() = source.path
}

/**
 * Les dossiers privés où sont les documents de la 1.x (D-065, C1) : [outputs], les sorties de ses outils, et [copies], celles
 * que [LegacyCopies] a mises à l'abri. Tout ce qui s'y trouve est montré, sauf une courte liste : une liste de ce qu'on
 * attend ferait taire un document imprévu.
 */
internal class LegacyFolders(private val outputs: File, private val copies: File) {
    /** Par son chemin : `getDir` créerait le dossier. */
    constructor(context: Context) : this(File(context.dataDir, "app_flutter"), LegacyCopies.homeIn(context))

    /** Du plus récent au plus ancien. */
    fun documents(): List<LegacyDocument> =
        (documentsOf(outputs) + documentsOf(copies)).sortedByDescending(LegacyDocument::writtenAt)

    /** Efface [document], et les dossiers qu'il laisse vides. Faux s'il en reste quelque chose. */
    fun erase(document: LegacyDocument): Boolean {
        val isErased = document.source.deleteRecursively()
        // `delete` refuse un dossier qui n'est pas vide : `all` s'arrête là.
        generateSequence(document.source.parentFile) { it.parentFile }
            .takeWhile { it != outputs && it != copies }
            .all(File::delete)
        return isErased
    }

    /** Efface les documents déchiffrés que la 1.x effaçait elle-même à chaque démarrage. */
    fun eraseDecrypted() = File(outputs, DECRYPTED).eraseOrThrow()

    /** Efface ce qui n'est pas un document : les données de l'OCR, et les enregistrements restés en route. */
    fun eraseUseless() {
        File(outputs, TESSDATA).eraseOrThrow()
        listOf(outputs, copies).flatMap { it.walkTopDown().filter(File::isUnfinished).toList() }.forEach(File::eraseOrThrow)
    }

    private fun documentsOf(folder: File): List<LegacyDocument> = folder.listFiles().orEmpty()
        .filterNot { folder == outputs && it.name in setOf(DECRYPTED, TESSDATA) }
        .flatMap { entry ->
            val files = entry.walkTopDown().filter { it.isFile && !it.isUnfinished }.sortedBy(File::getName).toList()
            when {
                files.isEmpty() -> emptyList()
                entry.isDirectory && IMAGES.matches(entry.name) -> listOf(document(entry, files))
                else -> files.map { document(it, listOf(it)) }
            }
        }

    private fun document(source: File, files: List<File>) = LegacyDocument(
        name = source.name,
        sizeBytes = files.sumOf(File::length),
        writtenAt = Instant.ofEpochMilli(files.maxOf(File::lastModified)),
        isDecrypted = DECRYPTED_FILE.matches(source.name),
        source = source,
        files = files,
    )

    private companion object {
        const val DECRYPTED = "decrypted"
        const val TESSDATA = "tessdata"

        /** Les images exportées d'un PDF, ou extraites : `<nom>_images_<date>`, `images_extraites_<date>`. */
        val IMAGES = Regex("(.*_images|images_extraites)_\\d+")

        /** Ce que « Déchiffrer » rendait jusqu'à la 1.12.1, à côté des autres sorties. */
        val DECRYPTED_FILE = Regex("dechiffre_\\d+\\.pdf")
    }
}
