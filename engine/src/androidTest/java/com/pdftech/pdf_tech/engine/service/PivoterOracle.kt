package com.pdftech.pdf_tech.engine.service

import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.OracleVerdicts
import com.pdftech.pdf_tech.engine.document.objects
import com.pdftech.pdf_tech.engine.document.stringOrNull
import org.json.JSONObject

/**
 * L'oracle de Pivoter (D-061, E1) : `corpus/pivoter.json`, écrit hors du moteur par `tools/make_oracle_pivoter.py`,
 * asset de l'APK de test. Ses cas, ses familles (un cas de chaque genre de document, que l'on fait passer par un tube et
 * que l'on annule), et le mode d'une sortie.
 */
internal object PivoterOracle {
    const val FULL = "full"
    const val INCREMENTAL = "incremental"

    private val json: JSONObject by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        JSONObject(assets.open("pivoter.json").use { String(it.readBytes()) })
    }

    val cases: List<OracleCase> by lazy { json.getJSONArray("cases").objects().map(::OracleCase) }

    /** Le cas de chaque famille, par son nom : petit, gros, chiffré, signé, incrémental, complet. */
    val families: Map<String, OracleCase> by lazy {
        val chosen = json.getJSONObject("families")
        chosen.keys().asSequence().associateWith { family -> cases.single { it.id == chosen.getString(family) } }
    }

    /** Le mode d'enregistrement de [output] : un ajout commence par l'entrée, octet pour octet. */
    fun modeOf(output: ByteArray, input: ByteArray): String = if (output.startsWith(input)) INCREMENTAL else FULL
}

/**
 * Un cas de l'oracle : un fichier, un mot de passe (ou aucun), une rotation, l'issue attendue, et ce que PdfRenderer
 * ouvre sans mot de passe, de l'entrée et de la sortie attendue.
 */
internal class OracleCase(json: JSONObject) {
    val id: String = json.getString("id")
    val input: String = json.getString("input")
    val password: String? = json.stringOrNull("password")
    val rotation: Rotation = Rotation.valueOf(json.getString("rotation"))
    val pages: Int? = if (json.isNull("pages")) null else json.getInt("pages")
    val expected: JSONObject = json.getJSONObject("expected")
    val pdfiumOpensInput: Boolean = json.getJSONObject("pdfium").getBoolean("input")
    val pdfiumOpensOutput: Boolean = json.getJSONObject("pdfium").getBoolean("output")

    /** Le chiffrement attendu de la sortie (`none`, `kept`, `reencrypted`) ; nul pour un refus. */
    val encryption: String? = expected.stringOrNull("encryption")

    /**
     * [first] et [second], deux sorties de ce cas, sont la même : égales au `/ID` près, que PdfBox tire de l'heure
     * quand l'entrée n'en a pas ; chiffrées, de même taille seulement, leurs vecteurs (et leurs clés, rechiffrées)
     * étant tirés au sort. Leur contenu se compare alors sur PC (E2).
     */
    fun sameOutput(first: ByteArray, second: ByteArray): Boolean =
        if (encryption == NO_ENCRYPTION) withoutIds(first) == withoutIds(second) else first.size == second.size

    /** La demande du cas : tourner les pages de l'entrée, avec son mot de passe, dans [workspace]. */
    fun request(workspace: WorkspaceRef) = RotatePages(InputRef(0), workspace, rotation, password?.let(::Password))

    /** [outcome] est l'issue attendue : mêmes refus dans leur ordre, ou mêmes termes et même mode. */
    fun admits(outcome: Outcome<Outputs>, terms: PlanTerms?, mode: String?): Boolean =
        when (expected.getString("mode")) {
            "refused" -> outcome is Outcome.Refused && outcome.reasons == OracleVerdicts.refusalsOf(expected)
            else -> outcome is Outcome.Done && terms == OracleVerdicts.termsOf(expected) &&
                mode == expected.getString("mode")
        }

    private companion object {
        const val NO_ENCRYPTION = "none"

        /** L'identifiant du fichier, deux chaînes hexadécimales, partout où le dictionnaire de fin le porte. */
        val ID = Regex("""/ID\s*\[\s*<\p{XDigit}*>\s*<\p{XDigit}*>\s*]""")

        /** [bytes], chaque `/ID` vidé : lus en ISO-8859-1, un octet par caractère. */
        fun withoutIds(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1).replace(ID, "/ID[]")
    }
}
