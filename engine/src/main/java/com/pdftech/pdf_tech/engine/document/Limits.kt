package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Refusal

/** Un plafond (R-13) : au-delà de [ceiling], le document est refusé, `TooLarge(kind, ceiling)`. */
internal class Limit(val kind: LimitKind, val ceiling: Long) {
    init {
        require(ceiling > 0) { "un plafond nul : $kind" }
    }

    /** Le refus d'un document qui dépasse ce plafond. */
    val exceeded: Refusal.TooLarge get() = Refusal.TooLarge(kind, ceiling)

    /** [exceeded], si [value] dépasse le plafond ; nul sinon. */
    fun refusal(value: Long): Refusal.TooLarge? = exceeded.takeIf { value > ceiling }
}

/**
 * Les plafonds d'un outil sur un document (R-13, D-060, décision 3). La tâche les lit dans l'ordre de ses phases :
 * 1. avant la copie, la taille de l'entrée ([inputBytes]), dont le refus vient seul ;
 * 2. sur la copie, avant PdfBox, ce que compte sa structure ([refusalsOfStructure]) ;
 * 3. avec la garde, les pages ([withPages]), avec les refus de D-049 ; puis la révision ([revisionBytes]), seule.
 */
internal class ToolLimits(
    inputBytes: Long,
    encryptedInputBytes: Long,
    objects: Long,
    pages: Long,
    revisionBytes: Long,
) {
    val inputBytes = Limit(LimitKind.INPUT_BYTES, inputBytes)
    val encryptedInputBytes = Limit(LimitKind.ENCRYPTED_INPUT_BYTES, encryptedInputBytes)
    val objects = Limit(LimitKind.OBJECTS, objects)
    val pages = Limit(LimitKind.PAGES, pages)
    val revisionBytes = Limit(LimitKind.REVISION_BYTES, revisionBytes)

    init {
        require(encryptedInputBytes <= inputBytes) { "un chiffré plus grand que tout fichier" }
    }

    /**
     * Ce que la structure de [source] fait refuser avant PdfBox, tout à la fois (R-11) : un chiffré trop grand, trop
     * d'objets ([ObjectCount]). Le chiffrement se cherche dans tout le fichier quand la chaîne ne se suit pas, comme
     * le fait [DocumentFacts] (un refus de trop plutôt qu'un chiffré lu en clair), et seulement s'il en décide.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun refusalsOfStructure(source: ByteSource, checkpoint: () -> Unit): List<Refusal.TooLarge> {
        val count = ObjectCount.of(source, objects.ceiling, checkpoint)
        val encrypted = encryptedInputBytes.refusal(source.length)
            ?.takeIf { count.namesEncryption ?: StructureCheck.namesEncryption(source) }
        return listOfNotNull(encrypted, objects.refusal(count.objects))
    }

    /** [verdict], celui de la garde, avec le refus de [pageCount] pages au-delà de leur plafond, tout à la fois (R-11). */
    fun withPages(verdict: Verdict, pageCount: Int): Verdict {
        val tooMany = pages.refusal(pageCount.toLong()) ?: return verdict
        return Verdict.Refused((verdict as? Verdict.Refused)?.reasons.orEmpty() + tooMany)
    }
}

/**
 * Les plafonds de production, un bloc par outil : les seules valeurs écrites, les tests en construisent de petits
 * (D-060, décision 3). Valeurs de départ, à fixer par mesure sur le S9 en partie E, avec une marge de deux sur le tas
 * de `:pdf` (D-057, point 10).
 */
internal object Limits {
    val ROTATE = ToolLimits(
        inputBytes = 200 * MIB,
        // PdfBox lit chaque flux chiffré entier dans le tas pour le déchiffrer, et un flux peut faire tout le fichier.
        encryptedInputBytes = 64 * MIB,
        objects = 500_000,
        pages = 10_000,
        // `COSWriter` écrit la révision dans un `ByteArrayOutputStream`, puis la recopie : environ trois fois dans le tas.
        revisionBytes = 32 * MIB,
    )

    private const val MIB = 1024L * 1024
}
