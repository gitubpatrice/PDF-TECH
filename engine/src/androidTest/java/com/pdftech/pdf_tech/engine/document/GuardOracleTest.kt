package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * La garde contre l'oracle de P6 : `corpus/p6/plan.json`, la règle de D-049 écrite à part, en Python
 * (`tools/make_corpus_p6.py`, `expected`), et déjà confrontée au prototype sur trois appareils. Chaque cas : son
 * fichier ouvert avec son mot de passe, ses faits lus par l'ouverture unique, puis jugés.
 *
 * L'oracle ne rend que le premier refus : c'est le premier motif de la garde qui s'y compare (les suivants, sur la JVM,
 * `GuardTest`). Ses avertissements deviennent les termes du plan, et l'ajout à un chiffré non signé dont on n'a pas
 * les deux mots de passe, l'historique gardé, que D-052 fait accepter.
 */
class GuardOracleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scratch = File(instrumentation.targetContext.cacheDir, "guard-scratch")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(instrumentation.targetContext)
        scratch.deleteRecursively()
        scratch.mkdirs()
    }

    @Test
    fun everyCaseOfP6GetsTheVerdictOfTheIndependentRule() {
        val cases = oracleCases()
        assertCovers(cases)
        for (case in cases) {
            val opening = RandomAccessFile(Corpus.file(case.input), "r").channel.let { channel ->
                DocumentOpener.open(channel, case.password?.let(::Password), PdfMemory(scratch)) {}
            }
            assertWithMessage(case.id).that(opening).isInstanceOf(Opening.Opened::class.java)
            (opening as Opening.Opened).document.use { document ->
                val verdict = Guard.judge(document.facts, Modification(case.kind, setOfNotNull(case.field)))
                assertVerdict(case, verdict, document.facts)
            }
        }
    }

    private fun assertVerdict(case: OracleCase, verdict: Verdict, facts: DocumentFacts) {
        val expected = case.expected
        if (expected.getString("mode") == "refused") {
            assertWithMessage(case.id).that(verdict).isInstanceOf(Verdict.Refused::class.java)
            assertWithMessage("${case.id} : premier motif")
                .that((verdict as Verdict.Refused).reasons.first()).isEqualTo(refusalOf(expected))
            return
        }
        assertWithMessage(case.id).that(verdict).isInstanceOf(Verdict.Allowed::class.java)
        val allowed = verdict as Verdict.Allowed
        val mode = SaveMode.valueOf(expected.getString("mode").uppercase())
        assertWithMessage("${case.id} : mode").that(allowed.mode).isEqualTo(mode)
        assertWithMessage("${case.id} : termes").that(allowed.terms).isEqualTo(termsOf(expected, mode))
        val encryption = when {
            facts.encryption == null -> "none"
            mode == SaveMode.FULL -> "reencrypted"
            else -> "kept"
        }
        assertWithMessage("${case.id} : chiffrement").that(encryption).isEqualTo(expected.getString("encryption"))
    }

    private fun refusalOf(expected: JSONObject): Refusal = when (val reason = expected.getString("reason")) {
        "permission" -> Refusal.RightDenied(qpdfRight(expected.getString("permission")))
        "certification" -> Refusal.Certified(Guard.certificationLevel(expected.getInt("p")))
        "locked_field" -> Refusal.LockedField(expected.getString("field"))
        "broken_structure" -> Refusal.RepairNeedsOwnerPassword
        else -> error("motif inconnu de l'oracle : $reason")
    }

    private fun termsOf(expected: JSONObject, mode: SaveMode): PlanTerms {
        val warnings = expected.warnings()
        val historyKept = mode == SaveMode.INCREMENTAL && expected.getString("encryption") == "kept" &&
            "signed" !in warnings
        return PlanTerms(
            consequences = warnings.mapNotNull(CONSEQUENCES::get).toSet() +
                setOfNotNull(Consequence.HistoryKept.takeIf { historyKept }),
            notices = setOfNotNull(Notice.SignedRevisionKept.takeIf { "signed" in warnings }),
        )
    }

    /** L'oracle couvre chaque branche de la règle : régénéré plus pauvre, il ferait passer ce test à vide. */
    private fun assertCovers(cases: List<OracleCase>) {
        val expected = cases.map { it.expected }
        assertThat(expected.map { it.getString("mode") }.toSet()).containsExactly("refused", "full", "incremental")
        assertThat(expected.mapNotNull { it.optString("reason").ifEmpty { null } }.toSet())
            .containsExactly("permission", "certification", "locked_field", "broken_structure")
        assertThat(expected.flatMap { it.warnings() }.toSet())
            .containsExactly("signed", "signature_lost", "usage_rights_removed")
        assertThat(expected.mapNotNull { it.optString("encryption").ifEmpty { null } }.toSet())
            .containsExactly("none", "kept", "reencrypted")
        assertThat(cases.map { it.kind }.toSet()).containsExactlyElementsIn(ModificationKind.entries)
    }

    private fun oracleCases(): List<OracleCase> {
        val plan = instrumentation.context.assets.open("p6/plan.json").use { JSONObject(String(it.readBytes())) }
        val cases = plan.getJSONArray("cases")
        return (0 until cases.length()).map { OracleCase(cases.getJSONObject(it)) }
    }

    /** Un cas de l'oracle : un fichier, ouvert avec un mot de passe ou sans, une modification, et le verdict attendu. */
    private class OracleCase(json: JSONObject) {
        val id: String = json.getString("id")
        val input: String = json.getString("input")
        val password: String? = if (json.isNull("password")) null else json.getString("password")
        val kind: ModificationKind = ModificationKind.valueOf(json.getString("modification"))
        val field: String? = if (json.isNull("field")) null else json.getString("field")
        val expected: JSONObject = json.getJSONObject("expected")
    }

    private companion object {
        val CONSEQUENCES = mapOf(
            "signature_lost" to Consequence.SignatureLost,
            "usage_rights_removed" to Consequence.UsageRightsRemoved,
        )

        /** Les avertissements d'un verdict de l'oracle ; aucun pour un refus. */
        fun JSONObject.warnings(): List<String> =
            optJSONArray("warnings")?.let { array -> (0 until array.length()).map(array::getString) }.orEmpty()
    }
}
