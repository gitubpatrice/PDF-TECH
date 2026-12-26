package com.pdftech.pdf_tech.engine.document

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Le corpus du dépôt (`corpus/`, produit sans PdfBox par `tools/make_corpus.py`, `make_corpus_p6.py` et
 * `make_corpus_limites.py`, D-054),
 * asset de l'APK de test, et ses faits (`corpus/FACTS.json`), relus par pikepdf sur chaque fichier produit : les
 * attentes des tests viennent du générateur, jamais de la mémoire de l'auteur (docs/03-ARCHITECTURE.md §12).
 *
 * S'y ajoute le corpus que `adb` pousse ([PushedCorpus]) : le corpus réel (D-061, E2), nommé `reel/…`, des PDF
 * publics, jamais dans le dépôt ni dans l'APK, téléchargés et vérifiés par leur empreinte sur PC
 * (`tools/fetch_corpus_reel.py`), puis poussés dans [realFolder] ; ses faits, lus de même, sont l'asset
 * `reel-facts.json`. Et le corpus de mesure (D-061, E3.2), nommé `mesures/…` : des PDF trop gros pour le dépôt, écrits
 * sur PC par `tools/make_corpus_mesures.py` et poussés dans [measureFolder] ; son manifeste est l'asset `mesures.json`.
 */
internal object Corpus {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Le préfixe d'un fichier du corpus réel, dans l'oracle et dans ses faits. */
    const val REAL = PushedCorpus.REAL

    /** Le préfixe d'un fichier du corpus de mesure, dans ses cas. */
    const val MEASURES = PushedCorpus.MEASURES

    private val external: File = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))

    /** Où `adb` pousse le corpus réel : le stockage externe du test, que les photographies de l'appli laissent. */
    val realFolder: File = PushedCorpus.realFolderIn(external)

    /** Où `adb` pousse le corpus de mesure, à côté du corpus réel. */
    val measureFolder: File = PushedCorpus.measureFolderIn(external)

    /**
     * Où [file] copie les assets : un dossier du test, que les photographies de l'espace de l'appli laissent hors champ.
     * Pas dans le cache : Android le vide quand le disque se remplit, ce que font les tests de la place, et une copie
     * effacée en cours d'exécution rendrait l'entrée de chaque test suivant illisible (vu sur l'API 34, reproduit par
     * `pm trim-caches`).
     */
    val copies: File = instrumentation.targetContext.getDir("corpus", Context.MODE_PRIVATE)

    /** Les faits de chaque fichier, par chemin relatif à `corpus/` (`p6/…` pour le corpus de P6). */
    val facts: Map<String, FileFacts> by lazy { factsOf("FACTS.json") }

    /** Les faits de chaque fichier du corpus réel, par son nom dans l'oracle (`reel/…`). */
    val realFacts: Map<String, FileFacts> by lazy { factsOf("reel-facts.json") }

    /** Les fichiers sains chiffrés par mot de passe ([ExpectedEncryption.STANDARD]), et leur chiffrement. */
    val standardEncrypted: Map<String, ExpectedEncryption> by lazy {
        facts.filterValues { !it.damaged && it.encryption?.filter == ExpectedEncryption.STANDARD }
            .mapValues { it.value.encryption!! }
    }

    /** L'oracle [name], écrit sur PC à côté du corpus, asset de l'APK de test. */
    fun oracle(name: String): JSONObject =
        instrumentation.context.assets.open(name).use { JSONObject(String(it.readBytes())) }

    private fun factsOf(asset: String): Map<String, FileFacts> {
        val files = oracle(asset).getJSONObject("files")
        return files.keys().asSequence().associateWith { FileFacts(files.getJSONObject(it)) }
    }

    private val copied = HashSet<String>()

    /**
     * [name] : un fichier du corpus réel ou du corpus de mesure, là où `adb` l'a poussé ; sinon l'asset, copié dans
     * [copies] une fois par exécution (une copie d'une exécution précédente peut venir d'un autre corpus) : PdfBox lit
     * un descripteur, pas un flux.
     */
    fun file(name: String): File = PushedCorpus.fileIn(external, name) ?: copied(name)

    /**
     * Le jumeau en clair du chiffré [name] de [standardEncrypted] (`corpus/jumeaux/`, D-062, B.5.3, point 9) : le même
     * document, enregistré sans chiffrement par pikepdf (`tools/make_corpus_jumeaux.py`), l'oracle de la copie réécrite.
     */
    fun twinOf(name: String): File = file("$TWINS/$name")

    private const val TWINS = "jumeaux"

    @Synchronized
    private fun copied(name: String): File = File(copies, name).also { copy ->
        if (copied.add(name)) {
            copy.parentFile?.mkdirs()
            instrumentation.context.assets.open(name).use { input -> copy.outputStream().use { input.copyTo(it) } }
        }
    }
}

/**
 * Les faits d'un fichier du corpus, tels que FACTS.json les écrit (clés : corpus/README.md) ; nul : sans objet (fichier
 * abîmé, ou dont qpdf ne connaît pas le chiffrement).
 */
internal class FileFacts(json: JSONObject) {
    val damaged: Boolean = json.getBoolean("damaged")

    /** Abîmé, tiré d'un fichier chiffré : il ne doit jamais s'ouvrir comme s'il ne l'était pas. */
    val encrypted: Boolean = json.optBoolean("encrypted")

    /** Abîmé et chiffré : le mot de passe utilisateur du fichier dont il est tiré (d'un fichier sain : [encryption]). */
    val user: String? = json.stringOrNull("user")
    val pages: Int? = json.intOrNull("pages")
    val encryption: ExpectedEncryption? = json.optJSONObject("encryption")?.let(::ExpectedEncryption)
    val signatures: Int? = json.intOrNull("signatures")

    /** Le `P` de la certification, lu par prudence ; nul sans certification. */
    val certification: Int? = json.intOrNull("certification")

    /** Le `P` le plus strict des signatures d'approbation ; nul si aucune n'en impose. */
    val signatureLock: Int? = json.intOrNull("signature_lock")
    val locks: List<ExpectedLock>? = json.optJSONArray("locks")?.objects()?.map(::ExpectedLock)
    val usageRights: Boolean? = json.booleanOrNull("usage_rights")
    val appendOnly: Boolean? = json.booleanOrNull("append_only")
    val structureSound: Boolean? = json.booleanOrNull("structure_sound")
}

/** Un verrou de champ signé (`/Lock`, ou une référence FieldMDP de la signature), relu par qpdf. */
internal class ExpectedLock(json: JSONObject) {
    /** `/Action` sans sa barre ; nul s'il manque. */
    val action: String? = json.stringOrNull("action")
    val fields: Set<String> = json.getJSONArray("fields").strings().toSet()
}

internal class ExpectedEncryption(json: JSONObject) {
    val filter: String = json.getString("filter")
    val revision: Int? = json.intOrNull("revision")
    val user: String? = json.stringOrNull("user")
    val owner: String? = json.stringOrNull("owner")

    /** Les droits du mot de passe utilisateur, lus par qpdf (`pikepdf.Permissions`). */
    val userRights: Set<DocumentRight>? = json.optJSONArray("user_rights")?.strings()?.map(::qpdfRight)?.toSet()

    /**
     * Un rechiffrement garde ses deux mots de passe tels quels (D-057) : jugé par le générateur, d'après RFC 4013,
     * sans PdfBox (`keeps_passwords`, tools/make_corpus.py).
     */
    val reencryptable: Boolean? = json.booleanOrNull("reencryptable")

    companion object {
        /** Le gestionnaire du chiffrement par mot de passe. */
        const val STANDARD = "Standard"

        /** Le gestionnaire du chiffrement par certificat. */
        const val PUBLIC_KEY = "Adobe.PubSec"
    }
}

/**
 * Le droit que qpdf et pikepdf nomment [name] (`pikepdf.Permissions`), comme FACTS.json et `corpus/p6/plan.json` les
 * écrivent : le nom du code en minuscules, sauf l'impression, que qpdf dit « basse résolution ».
 */
internal fun qpdfRight(name: String): DocumentRight =
    if (name == "print_lowres") DocumentRight.PRINT else DocumentRight.valueOf(name.uppercase())

/** Lectures des JSON du corpus (FACTS.json, `p6/plan.json`) : une clé absente ou `null` donne nul. */
internal fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)

internal fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

private fun JSONObject.booleanOrNull(key: String): Boolean? = if (isNull(key)) null else getBoolean(key)
