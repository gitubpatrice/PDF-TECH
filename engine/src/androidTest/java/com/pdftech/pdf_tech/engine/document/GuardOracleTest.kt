package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.AllowedChanges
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
 * La garde contre l'oracle de P6 : `corpus/p6/plan.json`, la règle de D-049 et D-056 écrite à part, en Python
 * (`tools/make_corpus_p6.py`, `expected`). Chaque cas : son fichier ouvert avec son mot de passe, ses faits lus par
 * l'ouverture unique, puis jugés ; le verdict se compare en entier, tous les motifs d'un refus dans leur ordre, ou le
 * mode et les termes d'un enregistrement permis.
 */
class GuardOracleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scratch = File(instrumentation.targetContext.cacheDir, "guard-scratch")

    /** Une mémoire de travail sans plafond qui compte : ce test juge la garde, pas la place. */
    private fun memory() = PdfMemory(scratch, UNBOUNDED, TestLimits.NO_WORKING_CEILING)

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
                DocumentOpener.open(channel, case.password?.let(::Password), memory()) {}
            }
            assertWithMessage(case.id).that(opening).isInstanceOf(Opening.Opened::class.java)
            (opening as Opening.Opened).document.use { document ->
                val facts = document.facts
                assertWithMessage("${case.id} : ouvert par").that(facts.openedBy).isEqualTo(case.opening)
                val verdict = Guard.judge(facts, case.modification)
                assertWithMessage(case.id).that(verdict).isEqualTo(case.verdict)
                if (verdict is Verdict.Allowed) {
                    assertWithMessage("${case.id} : chiffrement")
                        .that(encryptionAfter(facts, verdict.mode)).isEqualTo(case.encryption)
                }
            }
        }
    }

    /** Ce que devient le chiffrement de l'entrée, enregistrée selon [mode] (D-049). */
    private fun encryptionAfter(facts: DocumentFacts, mode: SaveMode): String = when {
        facts.encryption == null -> "none"
        mode == SaveMode.FULL -> "reencrypted"
        else -> "kept"
    }

    /** L'oracle couvre chaque branche de la règle : régénéré plus pauvre, il ferait passer ce test à vide. */
    private fun assertCovers(cases: List<OracleCase>) {
        val verdicts = cases.map { it.verdict }
        val refusals = verdicts.filterIsInstance<Verdict.Refused>()
        val allowed = verdicts.filterIsInstance<Verdict.Allowed>()
        assertThat(refusals.flatMap { it.reasons }.map { it::class }.toSet()).containsExactly(
            Refusal.RightDenied::class,
            Refusal.Certified::class,
            Refusal.SignatureLocked::class,
            Refusal.LockedField::class,
            Refusal.RepairNeedsBothPasswords::class,
            Refusal.RepairCannotKeepPasswords::class,
        )
        assertThat(refusals.flatMap { it.reasons }.filterIsInstance<Refusal.Certified>().map { it.allowed }.toSet())
            .containsExactlyElementsIn(AllowedChanges.entries)
        assertThat(refusals.flatMap { it.reasons }.filterIsInstance<Refusal.SignatureLocked>().map { it.allowed })
            .containsAtLeast(AllowedChanges.NONE, AllowedChanges.FORM_FILLING)
        assertWithMessage("un refus à plusieurs motifs").that(refusals.any { it.reasons.size > 1 }).isTrue()
        assertThat(allowed.map { it.mode }.toSet()).containsExactlyElementsIn(SaveMode.entries)
        assertThat(allowed.flatMap { it.terms.consequences }.toSet()).containsExactlyElementsIn(CONSEQUENCES.values)
        assertThat(allowed.flatMap { it.terms.notices }.toSet()).containsExactlyElementsIn(NOTICES.values)
        assertThat(cases.mapNotNull { it.encryption }.toSet()).containsExactly("none", "kept", "reencrypted")
        assertThat(cases.map { it.opening }.toSet()).containsExactly(null, "user", "owner")
        assertThat(cases.flatMap { it.modification.kinds }.toSet()).containsExactlyElementsIn(ModificationKind.entries)
        assertWithMessage("une modification à plusieurs genres")
            .that(cases.any { it.modification.kinds.size > 1 }).isTrue()
    }

    private fun oracleCases(): List<OracleCase> {
        val plan = instrumentation.context.assets.open("p6/plan.json").use { JSONObject(String(it.readBytes())) }
        return plan.getJSONArray("cases").objects().map(::OracleCase)
    }

    /**
     * Un cas de l'oracle : un fichier, ouvert sans mot de passe, par son utilisateur ou par son propriétaire, une
     * modification, et le verdict attendu, avec ce que devient le chiffrement s'il est permis.
     */
    private class OracleCase(json: JSONObject) {
        val id: String = json.getString("id")
        val input: String = json.getString("input")
        val password: String? = json.stringOrNull("password")
        val opening: String? = json.stringOrNull("opening")
        val modification = Modification(
            kinds = json.getJSONArray("kinds").strings().map(ModificationKind::valueOf).toSet(),
            fields = setOfNotNull(json.stringOrNull("field")),
        )
        val verdict: Verdict = verdictOf(json.getJSONObject("expected"))
        val encryption: String? = json.getJSONObject("expected").stringOrNull("encryption")
    }

    private companion object {
        /** Une mémoire de travail sans plafond qui compte : ce test juge les verdicts, pas la place. */
        const val UNBOUNDED = Long.MAX_VALUE

        val CONSEQUENCES = mapOf(
            "signature_lost" to Consequence.SignatureLost,
            "usage_rights_lost" to Consequence.UsageRightsLost,
            "history_kept" to Consequence.HistoryKept,
        )
        val NOTICES = mapOf("signed_revision_kept" to Notice.SignedRevisionKept)

        fun verdictOf(expected: JSONObject): Verdict = when (val mode = expected.getString("mode")) {
            "refused" -> Verdict.Refused(expected.getJSONArray("reasons").objects().map(::refusalOf))
            else -> Verdict.Allowed(
                SaveMode.valueOf(mode.uppercase()),
                PlanTerms(
                    consequences = expected.getJSONArray("consequences").strings().map(CONSEQUENCES::getValue).toSet(),
                    notices = expected.getJSONArray("notices").strings().map(NOTICES::getValue).toSet(),
                ),
            )
        }

        fun refusalOf(reason: JSONObject): Refusal = when (val name = reason.getString("reason")) {
            "permission" -> Refusal.RightDenied(qpdfRight(reason.getString("permission")))
            "certification" -> Refusal.Certified(AllowedChanges.valueOf(reason.getString("allowed")))
            "signature_lock" -> Refusal.SignatureLocked(AllowedChanges.valueOf(reason.getString("allowed")))
            "locked_field" -> Refusal.LockedField(reason.getString("field"))
            "repair_needs_both_passwords" -> Refusal.RepairNeedsBothPasswords
            "repair_cannot_keep_passwords" -> Refusal.RepairCannotKeepPasswords
            else -> error("motif inconnu de l'oracle : $name")
        }

        /** Qui a ouvert le document, dans les mots de l'oracle : nul s'il n'est pas chiffré. */
        val DocumentFacts.openedBy: String?
            get() = encryption?.let { if (it.openedAsOwner) "owner" else "user" }
    }
}
