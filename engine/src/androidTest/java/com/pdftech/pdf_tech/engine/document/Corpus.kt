package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.io.File

/**
 * Le corpus du dépôt (`corpus/`, produit sans PdfBox par `tools/make_corpus.py` et `tools/make_corpus_p6.py`, D-054),
 * asset de l'APK de test, et ses faits (`corpus/FACTS.json`), relus par pikepdf sur chaque fichier produit : les
 * attentes des tests viennent du générateur, jamais de la mémoire de l'auteur (docs/03-ARCHITECTURE.md §12).
 */
internal object Corpus {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val copies = File(instrumentation.targetContext.cacheDir, "corpus")

    /** Les faits de chaque fichier, par chemin relatif à `corpus/` (`p6/…` pour le corpus de P6). */
    val facts: Map<String, FileFacts> by lazy {
        val files = JSONObject(instrumentation.context.assets.open("FACTS.json").use { String(it.readBytes()) })
            .getJSONObject("files")
        files.keys().asSequence().associateWith { FileFacts(files.getJSONObject(it)) }
    }

    private val copied = HashSet<String>()

    /**
     * [name], copié de l'asset dans le cache, une fois par exécution (une copie d'une exécution précédente peut venir
     * d'un autre corpus) : PdfBox lit un descripteur, pas un flux.
     */
    @Synchronized
    fun file(name: String): File = File(copies, name).also { copy ->
        if (copied.add(name)) {
            copy.parentFile?.mkdirs()
            instrumentation.context.assets.open(name).use { input -> copy.outputStream().use { input.copyTo(it) } }
        }
    }
}

/** Les faits d'un fichier du corpus, tels que FACTS.json les écrit ; nul : sans objet (fichier abîmé, ou chiffré par certificat). */
internal class FileFacts(json: JSONObject) {
    val damaged: Boolean = json.getBoolean("damaged")
    val pages: Int? = json.intOrNull("pages")
    val encryption: ExpectedEncryption? = json.optJSONObject("encryption")?.let(::ExpectedEncryption)
    val signatures: Int? = json.intOrNull("signatures")
    val certification: Int? = json.intOrNull("certification")
    val usageRights: Boolean? = json.booleanOrNull("usage_rights")
    val appendOnly: Boolean? = json.booleanOrNull("append_only")
    val perms: Boolean? = json.booleanOrNull("perms")
    val structureSound: Boolean? = json.booleanOrNull("structure_sound")
}

internal class ExpectedEncryption(json: JSONObject) {
    val filter: String = json.getString("filter")
    val revision: Int? = json.intOrNull("revision")
    val permissions: Int? = json.intOrNull("permissions")
    val user: String? = json.stringOrNull("user")
    val owner: String? = json.stringOrNull("owner")

    /** Les droits du mot de passe utilisateur, lus par qpdf (`pikepdf.Permissions`), sous les noms de [Right.id]. */
    val userRights: Set<String>? = json.optJSONArray("user_rights")?.let { array ->
        (0 until array.length()).map(array::getString).toSet()
    }
}

private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

private fun JSONObject.booleanOrNull(key: String): Boolean? = if (isNull(key)) null else getBoolean(key)

private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
