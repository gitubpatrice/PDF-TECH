package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.CertificationLevel
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.DocumentRight
import com.pdftech.pdf_tech.engine.contract.Notice
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal

/**
 * Les cinq genres de modification d'un document (docs/phase1/P6-enregistrement.md § Règle de choix) : ce que la règle
 * distingue. Les outils qui modifient un document en sont chacun un.
 */
internal enum class ModificationKind {
    /** Créer une annotation (visionneuse, Annoter). */
    ANNOTATE,

    /** Remplir des champs nommés. */
    FILL,

    /** `/Info` et XMP (Métadonnées). */
    METADATA,

    /** Tourner une page (Pivoter). */
    ROTATE,

    /** Dessiner sur une page : filigrane, tampon, en-tête et pied de page, numéros, signature manuscrite. */
    DRAW,
}

/** Ce qu'un outil fait au document qu'il modifie : son genre, et les champs qu'il écrit (remplir seulement). */
internal data class Modification(val kind: ModificationKind, val fields: Set<String> = emptySet()) {
    init {
        require(fields.isEmpty() || kind == ModificationKind.FILL) { "seul un remplissage écrit des champs" }
    }
}

/** Comment s'enregistre un document modifié (D-049). */
internal enum class SaveMode {
    /** Réécriture complète : la sortie ne garde rien des révisions d'avant ; chiffrée, elle est rechiffrée. */
    FULL,

    /** Ajout d'une révision : la sortie commence par les octets de l'entrée, à l'identique, chiffrement compris. */
    INCREMENTAL,
}

/** Ce que la garde dit d'un outil sur un document. */
internal sealed interface Verdict {
    /** Tous les motifs, dans l'ordre de D-049 (R-11). */
    data class Refused(val reasons: List<Refusal>) : Verdict {
        init {
            require(reasons.isNotEmpty()) { "un refus sans motif" }
        }
    }

    /** Permis : enregistré selon [mode], avec les conséquences à accepter et les avis de [terms]. */
    data class Allowed(val mode: SaveMode, val terms: PlanTerms) : Verdict
}

/**
 * La garde des outils qui modifient un document (docs/03-ARCHITECTURE.md §5, D-049, D-052, D-056) : pure, elle ne lit
 * que les faits (R-15). La règle est celle que P6 a tenue sur trois appareils (`save/SavePlan.kt` du prototype),
 * écrite aussi à part, en Python, dans `tools/make_corpus_p6.py` (`expected`), qui donne `corpus/p6/plan.json` : les
 * deux se confrontent sur l'appareil, cas par cas (`GuardOracleTest`).
 *
 * Le mode d'enregistrement et les termes du plan sortent d'une seule décision : `write` exécute ce mode, il ne le
 * redécide pas.
 */
internal object Guard {
    fun judge(facts: DocumentFacts, modification: Modification): Verdict {
        val reasons = refusals(facts, modification)
        return if (reasons.isEmpty()) allowed(facts) else Verdict.Refused(reasons)
    }

    /**
     * Les droits dont un seul suffit à permettre [kind], le plus direct d'abord : remplir est permis par le droit de
     * remplir ou par celui d'annoter, qui l'inclut (ISO 32000-1 tableau 22, bit 6) ; tourner une page relève de
     * l'assemblage.
     */
    fun rightsPermitting(kind: ModificationKind): List<DocumentRight> = when (kind) {
        ModificationKind.ANNOTATE -> listOf(DocumentRight.MODIFY_ANNOTATION)
        ModificationKind.FILL -> listOf(DocumentRight.MODIFY_FORM, DocumentRight.MODIFY_ANNOTATION)
        ModificationKind.METADATA, ModificationKind.DRAW -> listOf(DocumentRight.MODIFY_OTHER)
        ModificationKind.ROTATE -> listOf(DocumentRight.MODIFY_ASSEMBLY)
    }

    /**
     * Le niveau d'une certification de `P` [p] (ISO 32000-1 §12.8.2.2, tableau 254). Un `P` hors de 1 à 3 n'est pas
     * conforme : il compte comme le plus strict, un refus de trop plutôt qu'une modification interdite.
     */
    fun certificationLevel(p: Int): CertificationLevel = when (p) {
        FORM_FILLING_P -> CertificationLevel.FORM_FILLING
        FORM_FILLING_AND_ANNOTATIONS_P -> CertificationLevel.FORM_FILLING_AND_ANNOTATIONS
        else -> CertificationLevel.NO_CHANGES
    }

    /**
     * Dans l'ordre de D-049 : le droit, la certification, chaque champ écrit et verrouillé, puis la structure à réparer
     * d'un document qui ne peut être réécrit. Tous à la fois : l'utilisateur ne cherche pas en vain le mot de passe
     * du propriétaire d'un document certifié qui ne permet rien.
     */
    private fun refusals(facts: DocumentFacts, modification: Modification): List<Refusal> = buildList {
        facts.encryption?.rights?.let { rights ->
            val permitting = rightsPermitting(modification.kind)
            if (permitting.none(rights::allows)) add(Refusal.RightDenied(permitting.first()))
        }
        facts.signatures.certification?.let(::certificationLevel)
            ?.takeUnless { it.allows(modification.kind) }
            ?.let { add(Refusal.Certified(it)) }
        modification.fields.sorted().filter(facts.signatures::isLocked).forEach { add(Refusal.LockedField(it)) }
        if (!facts.structureSound && !facts.rewritable) add(Refusal.RepairNeedsOwnerPassword)
    }

    /**
     * Une structure à réparer se réécrit (l'ajout supposerait une chaîne saine) ; un document signé reçoit un ajout,
     * qui garde chaque signature valide pour sa version ; un document chiffré dont on n'a pas les deux mots de passe
     * aussi, son chiffrement tel quel ; tout autre se réécrit.
     */
    private fun allowed(facts: DocumentFacts): Verdict.Allowed {
        val signed = facts.signatures.hasDigitalSignature
        val usageRights = Consequence.UsageRightsRemoved.takeIf { facts.signatures.usageRights }
        return when {
            !facts.structureSound -> Verdict.Allowed(
                SaveMode.FULL,
                PlanTerms(consequences = setOfNotNull(Consequence.SignatureLost.takeIf { signed }, usageRights)),
            )
            signed -> Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms(notices = setOf(Notice.SignedRevisionKept)))
            !facts.rewritable -> Verdict.Allowed(
                SaveMode.INCREMENTAL,
                PlanTerms(consequences = setOf(Consequence.HistoryKept)),
            )
            else -> Verdict.Allowed(SaveMode.FULL, PlanTerms(consequences = setOfNotNull(usageRights)))
        }
    }

    /** ISO 32000-1 tableau 254 : P = 2 permet de remplir ; P = 3, aussi d'annoter ; P = 1, rien. */
    private fun CertificationLevel.allows(kind: ModificationKind): Boolean = when (this) {
        CertificationLevel.NO_CHANGES -> false
        CertificationLevel.FORM_FILLING -> kind == ModificationKind.FILL
        CertificationLevel.FORM_FILLING_AND_ANNOTATIONS ->
            kind == ModificationKind.FILL || kind == ModificationKind.ANNOTATE
    }

    /** Pas chiffré, ou chiffré et ouvert avec ses deux mots de passe : il peut être réécrit, rechiffré à l'identique. */
    private val DocumentFacts.rewritable: Boolean get() = encryption?.canReencrypt ?: true

    private const val FORM_FILLING_P = 2
    private const val FORM_FILLING_AND_ANNOTATIONS_P = 3
}
