package com.pdftech.pdf_tech.engine.service

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.OracleVerdicts
import com.pdftech.pdf_tech.engine.document.objects
import com.pdftech.pdf_tech.engine.document.stringOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File

/**
 * L'oracle de Pivoter (D-061, E1) : `corpus/pivoter.json`, écrit hors du moteur par `tools/make_oracle_pivoter.py`,
 * asset de l'APK de test. Ses cas, ses familles (un cas de chaque genre de document, que l'on fait passer par un tube et
 * que l'on annule), et le mode d'une sortie.
 */
internal object PivoterOracle {
    const val FULL = "full"
    const val INCREMENTAL = "incremental"

    /** Le mode attendu d'un cas qui se refuse. */
    const val REFUSED = "refused"

    private val json: JSONObject by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        JSONObject(assets.open("pivoter.json").use { String(it.readBytes()) })
    }

    private val all: List<OracleCase> by lazy { json.getJSONArray("cases").objects().map(::OracleCase) }

    private val chosen: Map<String, OracleCase> by lazy {
        val families = json.getJSONObject("families")
        families.keys().asSequence().associateWith { family -> all.single { it.id == families.getString(family) } }
    }

    /** Les cas de [part]. */
    fun cases(part: CorpusPart): List<OracleCase> = all.filter(part::holds)

    /**
     * Le cas de chaque famille de [part], par son nom : petit, gros, chiffré, signé, incrémental et complet pour le
     * corpus versionné ; « reel » pour le corpus réel.
     */
    fun families(part: CorpusPart): Map<String, OracleCase> =
        chosen.filterValues(part::holds).also { check(it.isNotEmpty()) { "aucune famille pour $part" } }

    /** Le mode d'enregistrement de [output] : un ajout commence par l'entrée, octet pour octet. */
    fun modeOf(output: ByteArray, input: ByteArray): String = modeOf(output.startsWith(input))

    /** Le même, lu en flux : un gros document ne tient pas deux fois dans le tas d'un processus de mesure. */
    fun modeOf(output: File, input: File): String = modeOf(output.startsWith(input))

    private fun modeOf(appended: Boolean) = if (appended) INCREMENTAL else FULL
}

/**
 * Les deux parts du corpus (D-061, E2) : le corpus versionné, asset de l'APK de test, et le corpus réel, que `adb`
 * pousse sur l'appareil. Les tests de la partie E jouent l'une puis l'autre ; chacune exporte dans son dossier.
 */
internal enum class CorpusPart(private val suffix: String) {
    VERSIONED(""),
    REAL("-reel"),
    ;

    fun holds(case: OracleCase): Boolean = holdsFile(case.input)

    /** [name], un fichier du corpus, dans l'oracle comme dans ses faits, est de cette part. */
    fun holdsFile(name: String): Boolean = name.startsWith(Corpus.REAL) == (this == REAL)

    /** Le dossier d'export de [suite] pour cette part : `matrice`, `matrice-reel`. */
    fun export(suite: String): String = suite + suffix

    /**
     * Les fichiers de cette part sont sur l'appareil. Le corpus réel absent arrête le test sur une hypothèse : sauté,
     * jamais vert (la CI n'a pas ces fichiers) ; présent en partie, c'est un échec : une copie interrompue ou périmée.
     */
    fun assumeOnTheDevice() {
        if (this == VERSIONED) return
        val files = Corpus.realFacts.keys.map(Corpus::file)
        assumeTrue("corpus réel absent de ${Corpus.realFolder}", files.any(File::exists))
        assertWithMessage("corpus réel incomplet dans ${Corpus.realFolder}").that(files.filterNot(File::exists))
            .isEmpty()
    }
}

/**
 * Un cas de l'oracle : un fichier, un mot de passe (ou aucun), une rotation, l'issue attendue, et ce que PdfRenderer
 * ouvre sans mot de passe, de l'entrée et de la sortie attendue, et de l'entrée avec le mot de passe du cas.
 */
internal class OracleCase(
    /** Le cas tel que l'oracle l'écrit : le service des mesures le reçoit ainsi, dans son processus (D-061, E3). */
    val json: JSONObject,
) {
    val id: String = json.getString("id")
    val input: String = json.getString("input")
    val password: String? = json.stringOrNull("password")
    val rotation: Rotation = Rotation.valueOf(json.getString("rotation"))
    val pages: Int? = if (json.isNull("pages")) null else json.getInt("pages")
    val expected: JSONObject = json.getJSONObject("expected")
    private val pdfium = json.getJSONObject("pdfium")
    val pdfiumOpensInput: Boolean = pdfium.getBoolean("input")
    val pdfiumOpensOutput: Boolean = pdfium.getBoolean("output")

    /**
     * PdfRenderer ouvre l'entrée avec le mot de passe du cas, comme il le fait à partir de l'API 35 (`pdfium.password`,
     * D-062, B.5.4.3) ; sans mot de passe, [pdfiumOpensInput].
     */
    val pdfiumOpensWithPassword: Boolean = if (password == null) pdfiumOpensInput else pdfium.getBoolean("password")

    /**
     * Le refus de l'ouverture elle-même par PdfBox, avec le mot de passe du cas : illisible, un mot de passe qui manque
     * ou qui n'est pas le bon, un chiffrement qu'il ne lit pas. Nul s'il l'ouvre, que l'outil soit refusé ensuite ou non.
     */
    val openingRefusal: Refusal? = if (writes) null else OracleVerdicts.refusalsOf(expected).singleOrNull(OPENING::contains)

    /** Le chiffrement attendu de la sortie (`none`, `kept`, `reencrypted`) ; nul pour un refus. */
    val encryption: String? = expected.stringOrNull("encryption")

    /** La sortie attendue est chiffrée, gardée ou rechiffrée. */
    val encryptsOutput: Boolean get() = encryption != null && encryption != NO_ENCRYPTION

    /**
     * [first] et [second], deux sorties de ce cas, sont la même : égales au `/ID` près, que PdfBox tire de l'heure
     * quand l'entrée n'en a pas ; chiffrées, de même taille seulement, leurs vecteurs (et leurs clés, rechiffrées)
     * étant tirés au sort. Leur contenu se compare alors sur PC (E2).
     */
    fun sameOutput(first: ByteArray, second: ByteArray): Boolean =
        if (encryption == NO_ENCRYPTION) withoutIds(first) == withoutIds(second) else first.size == second.size

    /** La demande du cas : tourner les pages de l'entrée, avec son mot de passe, dans [workspace]. */
    fun request(workspace: WorkspaceRef) = RotatePages(InputRef(0), workspace, rotation, password?.let(::Password))

    /** Le cas va jusqu'à l'écriture : son issue attendue est faite, en complet ou incrémental. */
    val writes: Boolean get() = expected.getString("mode") != PivoterOracle.REFUSED

    /** [outcome] est l'issue attendue : mêmes refus dans leur ordre, ou mêmes termes et même mode. */
    fun admits(outcome: Outcome<Outputs>, terms: PlanTerms?, mode: String?): Boolean =
        when (expected.getString("mode")) {
            PivoterOracle.REFUSED -> outcome is Outcome.Refused && outcome.reasons == OracleVerdicts.refusalsOf(expected)
            else -> outcome is Outcome.Done && plans(terms) && mode == expected.getString("mode")
        }

    /** Un plan aux termes [terms] est celui de l'issue attendue, avant son exécution (`check` seul, D-061, E3.4). */
    fun plans(terms: PlanTerms?): Boolean = writes && terms == OracleVerdicts.termsOf(expected)

    private companion object {
        const val NO_ENCRYPTION = "none"

        /** Les refus de l'ouverture elle-même : PdfBox n'a pas ouvert le document. */
        val OPENING = setOf(
            Refusal.Unreadable,
            Refusal.PasswordRequired,
            Refusal.WrongPassword,
            Refusal.CertificateEncryption,
            Refusal.UnknownEncryption,
        )

        /** L'identifiant du fichier, deux chaînes hexadécimales, partout où le dictionnaire de fin le porte. */
        val ID = Regex("""/ID\s*\[\s*<\p{XDigit}*>\s*<\p{XDigit}*>\s*]""")

        /** [bytes], chaque `/ID` vidé : lus en ISO-8859-1, un octet par caractère. */
        fun withoutIds(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1).replace(ID, "/ID[]")
    }
}
