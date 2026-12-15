package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.AllowedChanges
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import org.json.JSONObject

/**
 * Les mots des oracles écrits en Python (`corpus/p6/plan.json` par `tools/make_corpus_p6.py`, `corpus/pivoter.json`
 * par `tools/make_oracle_pivoter.py`, `corpus/mesures.json` par `tools/make_corpus_mesures.py`), traduits dans ceux
 * du contrat : un seul endroit pour [GuardOracleTest], la matrice de Pivoter et ses mesures.
 */
internal object OracleVerdicts {
    val CONSEQUENCES = mapOf(
        "signature_lost" to Consequence.SignatureLost,
        "usage_rights_lost" to Consequence.UsageRightsLost,
        "history_kept" to Consequence.HistoryKept,
    )
    val NOTICES = mapOf("signed_revision_kept" to Notice.SignedRevisionKept)

    /** Les termes d'un enregistrement permis (`mode` autre que `refused`). */
    fun termsOf(expected: JSONObject) = PlanTerms(
        consequences = expected.getJSONArray("consequences").strings().map(CONSEQUENCES::getValue).toSet(),
        notices = expected.getJSONArray("notices").strings().map(NOTICES::getValue).toSet(),
    )

    /** Tous les motifs d'un refus (`mode` `refused`), dans leur ordre. */
    fun refusalsOf(expected: JSONObject): List<Refusal> = expected.getJSONArray("reasons").objects().map(::refusalOf)

    private fun refusalOf(reason: JSONObject): Refusal = when (val name = reason.getString("reason")) {
        "unreadable" -> Refusal.Unreadable
        "password_required" -> Refusal.PasswordRequired
        "wrong_password" -> Refusal.WrongPassword
        "certificate_encryption" -> Refusal.CertificateEncryption
        "unknown_encryption" -> Refusal.UnknownEncryption
        "permission" -> Refusal.RightDenied(qpdfRight(reason.getString("permission")))
        "certification" -> Refusal.Certified(AllowedChanges.valueOf(reason.getString("allowed")))
        "signature_lock" -> Refusal.SignatureLocked(AllowedChanges.valueOf(reason.getString("allowed")))
        "locked_field" -> Refusal.LockedField(reason.getString("field"))
        "repair_needs_both_passwords" -> Refusal.RepairNeedsBothPasswords
        "repair_cannot_keep_passwords" -> Refusal.RepairCannotKeepPasswords
        "too_large" -> Refusal.TooLarge(LimitKind.valueOf(reason.getString("limit")), reason.getLong("ceiling"))
        else -> error("motif inconnu de l'oracle : $name")
    }
}
