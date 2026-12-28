package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import org.json.JSONObject
import java.io.File

/**
 * Le journal d'une publication chez un fournisseur de documents (D-063, D4) : ce qu'elle a créé, noté avant qu'un octet n'y
 * entre, et ce qui y est écrit en entier. L'appli morte en route, le démarrage suivant y lit quoi retirer, et quoi dire.
 *
 * Il naît avec le premier document créé, et disparaît avec la publication, finie ou retirée.
 */
internal class PublicationJournal(
    file: File,
    private val chosen: Uri,
    private val expected: Int,
) : AutoCloseable {
    private val journal = JournalFile(file)

    fun created(document: Uri, name: String) {
        if (!journal.exists()) journal.append(JSONObject().put(CHOSEN, chosen.toString()).put(EXPECTED, expected))
        journal.append(JSONObject().put(CREATED, document.toString()).put(NAME, name))
    }

    fun written(document: Uri) = journal.append(JSONObject().put(WRITTEN, document.toString()))

    override fun close() = journal.delete()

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
        fun read(file: File): Story? = JournalFile(file).read { facts ->
            facts.firstOrNull()?.let { header -> Story(Uri.parse(header.getString(CHOSEN)), header.getInt(EXPECTED), entriesOf(facts)) }
        }

        private fun entriesOf(facts: List<JSONObject>): List<Entry> {
            val written = facts.mapNotNull { fact -> fact.optString(WRITTEN).ifEmpty { null } }.toSet()
            return facts.filter { it.has(CREATED) }.map { fact ->
                val document = fact.getString(CREATED)
                Entry(Uri.parse(document), fact.getString(NAME), document in written)
            }
        }
    }
}
