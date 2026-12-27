package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Un document que l'appli remplace (R-19 ; D-063, E5 et E8) : sa copie de secours, et le journal qui dit où en est
 * l'écriture. Deux fichiers de même identifiant, dans le dossier de reprise, que ni Android ni la purge ne vident.
 *
 * Deux faits s'y notent, chacun avant le geste qu'il annonce : la copie est faite ([prepared]), puis l'original va s'ouvrir
 * en écriture ([touched]). Fini et relu, le remplacement s'oublie aussitôt ([forget]) : il ne se défait donc jamais.
 */
internal class Replacement private constructor(folder: File, val id: String) {
    /** Ce que le journal raconte ; [isTouched], l'original peut contenir n'importe quoi. */
    class Story(
        val document: Uri,
        val name: String,
        val original: FileFingerprint,
        val output: FileFingerprint,
        val isTouched: Boolean,
    )

    private val journal = JournalFile(File(folder, JOURNAL + id))

    val copy = File(folder, COPY + id)

    fun prepared(document: Uri, name: String, original: FileFingerprint, output: FileFingerprint) = journal.append(
        JSONObject().put(DOCUMENT, document.toString()).put(NAME, name)
            .put(ORIGINAL, json(original)).put(OUTPUT, json(output)),
    )

    fun touched() = journal.append(JSONObject().put(TOUCHED, true))

    /** Faux si une mort a coupé la première ligne du journal : l'original est intact. */
    fun isPrepared(): Boolean = journal.isStarted()

    /** Nul si le journal ne se lit plus, ou ne dit pas tout : l'état de l'original est alors inconnu. */
    fun story(): Story? = journal.read { facts ->
        facts.firstOrNull()?.let { header ->
            Story(
                document = Uri.parse(header.getString(DOCUMENT)),
                name = header.getString(NAME),
                original = fingerprint(header.getJSONObject(ORIGINAL)),
                output = fingerprint(header.getJSONObject(OUTPUT)),
                isTouched = facts.size > 1,
            )
        }
    }

    /** Remet l'original depuis sa copie, relue d'abord : abîmée, elle n'écraserait rien. */
    fun restore(documents: ChosenDocuments) {
        val story = story() ?: throw IOException("document inconnu")
        // Refusé avant son premier octet, ou déjà remis : il n'y a rien à réparer, et l'écriture serait refusée de nouveau.
        if (documents.fingerprintOf(story.document) == story.original) return
        if (copy.fingerprint() != story.original) throw IOException("copie de secours abîmée")
        documents.overwrite(story.document, copy)
    }

    /** Le journal d'abord : une copie seule s'efface au démarrage, un journal seul demanderait à l'utilisateur. */
    fun forget() {
        journal.delete()
        copy.delete()
    }

    companion object {
        private const val JOURNAL = "remplacement-"
        private const val COPY = "copie-"
        private const val DOCUMENT = "document"
        private const val NAME = "name"
        private const val ORIGINAL = "original"
        private const val OUTPUT = "output"
        private const val TOUCHED = "touched"
        private const val SIZE = "size"
        private const val SHA256 = "sha256"

        fun create(folder: File): Replacement {
            folder.mkdirs()
            return Replacement(folder, UUID.randomUUID().toString())
        }

        /** Celui de l'identifiant [id]. */
        fun of(folder: File, id: String): Replacement = Replacement(folder, id)

        /** Ceux dont [folder] garde le journal. */
        fun allIn(folder: File): List<Replacement> = idsIn(folder, JOURNAL).map { Replacement(folder, it) }

        /** Les copies qu'aucun journal ne nomme : une mort avant [prepared], l'original n'a pas été touché. */
        fun strayCopiesIn(folder: File): List<File> =
            (idsIn(folder, COPY) - idsIn(folder, JOURNAL)).map { File(folder, COPY + it) }

        private fun idsIn(folder: File, prefix: String): Set<String> =
            folder.list().orEmpty().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()

        private fun json(value: FileFingerprint) = JSONObject().put(SIZE, value.size).put(SHA256, value.sha256)

        private fun fingerprint(json: JSONObject) = FileFingerprint(json.getLong(SIZE), json.getString(SHA256))
    }
}
