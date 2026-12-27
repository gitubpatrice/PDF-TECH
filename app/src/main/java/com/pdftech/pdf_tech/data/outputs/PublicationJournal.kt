package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Le journal d'une publication chez un fournisseur de documents (D-063, D4) : ce qu'elle a créé, noté avant qu'un octet n'y
 * entre, et ce qui y est écrit en entier. L'appli morte en route, le démarrage suivant y lit quoi retirer, et quoi dire.
 *
 * Une ligne par fait, ajoutée puis synchronisée : le reste du fichier ne se réécrit jamais, et une mort pendant l'ajout ne
 * peut perdre que la dernière ligne, dont le fait n'a pas eu lieu. Il naît avec le premier document créé, et disparaît avec
 * la publication, finie ou retirée.
 */
internal class PublicationJournal(
    private val file: File,
    private val chosen: Uri,
    private val expected: Int,
) : AutoCloseable {
    fun created(document: Uri, name: String) {
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            append(JSONObject().put(CHOSEN, chosen.toString()).put(EXPECTED, expected))
        }
        append(JSONObject().put(CREATED, document.toString()).put(NAME, name))
    }

    fun written(document: Uri) = append(JSONObject().put(WRITTEN, document.toString()))

    override fun close() {
        file.delete()
    }

    private fun append(line: JSONObject) = FileOutputStream(file, true).use { target ->
        target.write("$line\n".toByteArray())
        target.fd.sync()
    }

    /** Un document d'une publication interrompue. */
    class Entry(val document: Uri, val name: String, val written: Boolean)

    /** Ce qu'un journal raconte : ce que le sélecteur avait rendu, le nombre de sorties prévues, et les documents créés. */
    class Story(val chosen: Uri, val expected: Int, val entries: List<Entry>)

    companion object {
        private const val PREFIX = "publication-"
        private const val CHOSEN = "chosen"
        private const val EXPECTED = "expected"
        private const val CREATED = "created"
        private const val NAME = "name"
        private const val WRITTEN = "written"

        fun fileIn(folder: File, id: String): File = File(folder, "$PREFIX$id")

        /** Les journaux que [folder] garde. */
        fun filesIn(folder: File): List<File> = folder.listFiles { file -> file.name.startsWith(PREFIX) }.orEmpty().toList()

        /** Ce que dit le journal [file] ; nul si même sa première ligne manque : rien n'avait encore été créé. */
        fun read(file: File): Story? {
            val lines = file.readLines().mapNotNull(::parse)
            val header = lines.firstOrNull()?.takeIf { it.has(CHOSEN) } ?: return null
            val written = lines.mapNotNull { line -> line.optString(WRITTEN).ifEmpty { null } }.toSet()
            val entries = lines.filter { it.has(CREATED) }.map { line ->
                val document = line.getString(CREATED)
                Entry(Uri.parse(document), line.getString(NAME), document in written)
            }
            return Story(Uri.parse(header.getString(CHOSEN)), header.getInt(EXPECTED), entries)
        }

        private fun parse(line: String): JSONObject? = try {
            JSONObject(line)
        } catch (expected: JSONException) {
            null
        }
    }
}
