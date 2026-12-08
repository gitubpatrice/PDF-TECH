package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission

/**
 * Un droit que le chiffrement standard accorde ou refuse à qui ouvre avec le mot de passe utilisateur
 * (ISO 32000-1 §7.6.3.2, tableau 22). [id] : le nom que lui donnent qpdf et pikepdf, donc `corpus/p6/plan.json`.
 */
internal enum class Right(val id: String) {
    PRINT("print_lowres"),
    MODIFY_OTHER("modify_other"),
    EXTRACT("extract"),
    MODIFY_ANNOTATION("modify_annotation"),
    MODIFY_FORM("modify_form"),
    ACCESSIBILITY("accessibility"),
    MODIFY_ASSEMBLY("modify_assembly"),
    PRINT_HIGHRES("print_highres"),
}

/**
 * Les droits accordés par l'entier `/P` d'un dictionnaire de chiffrement, **lus selon sa révision** `/R`, comme le
 * fait qpdf : en R2, les droits de R3 n'ont pas de bit à eux et suivent celui dont ils dérivent (remplir suit
 * annoter, l'accessibilité suit l'extraction, l'assemblage suit « modifier », l'impression fidèle suit l'impression).
 * Le même entier ne dit donc pas la même chose en R2 et en R6 : un rechiffrement réécrit les droits un à un
 * ([toAccessPermission]), jamais `/P` tel quel. `AccessPermission.canAssembleDocument()` de PdfBox lit le bit 11
 * quelle que soit la révision (P6) : rien ne s'en sert pour lire. Repris du prototype (`save/Rights.kt`).
 */
internal data class Rights(val granted: Set<Right>) {
    fun allows(right: Right): Boolean = right in granted

    /** Les mêmes droits, en bits de révision 3 et suivantes : celles qu'écrit un rechiffrement AES-256 (R6). */
    fun toAccessPermission(): AccessPermission = AccessPermission().apply {
        setCanPrint(allows(Right.PRINT))
        setCanModify(allows(Right.MODIFY_OTHER))
        setCanExtractContent(allows(Right.EXTRACT))
        setCanModifyAnnotations(allows(Right.MODIFY_ANNOTATION))
        setCanFillInForm(allows(Right.MODIFY_FORM))
        setCanExtractForAccessibility(allows(Right.ACCESSIBILITY))
        setCanAssembleDocument(allows(Right.MODIFY_ASSEMBLY))
        setCanPrintFaithful(allows(Right.PRINT_HIGHRES))
    }

    companion object {
        val ALL = Rights(Right.entries.toSet())

        /**
         * Les droits que [permissions] (`/P`) accorde dans un chiffrement de révision [revision] (`/R`). Comme qpdf :
         * l'impression fidèle exige aussi l'impression (le bit 12 n'en dit que la qualité, tableau 22 ; mesuré sur
         * `limites/chiffre-impression-fidele-seule`), et remplir les formulaires se lit au seul bit 9, quand la norme
         * l'accorde aussi par le bit 6 : un refus de trop, jamais un droit de trop.
         */
        fun of(permissions: Int, revision: Int): Rights {
            val bits = if (revision < FIRST_REVISION_WITH_ALL_BITS) REVISION_2_BITS else REVISION_3_BITS
            val granted = Right.entries.filter { permissions and (1 shl (bits.getValue(it) - 1)) != 0 }.toSet()
            return Rights(if (Right.PRINT in granted) granted else granted - Right.PRINT_HIGHRES)
        }

        private const val FIRST_REVISION_WITH_ALL_BITS = 3

        /** Le bit (compté à partir de 1, ISO 32000-1 tableau 22) qui accorde chaque droit, à partir de R3. */
        private val REVISION_3_BITS = mapOf(
            Right.PRINT to 3,
            Right.MODIFY_OTHER to 4,
            Right.EXTRACT to 5,
            Right.MODIFY_ANNOTATION to 6,
            Right.MODIFY_FORM to 9,
            Right.ACCESSIBILITY to 10,
            Right.MODIFY_ASSEMBLY to 11,
            Right.PRINT_HIGHRES to 12,
        )

        /** En R2, seuls les bits 3 à 6 existent ; les quatre autres droits suivent celui dont ils dérivent. */
        private val REVISION_2_BITS = REVISION_3_BITS + mapOf(
            Right.MODIFY_FORM to 6,
            Right.ACCESSIBILITY to 5,
            Right.MODIFY_ASSEMBLY to 4,
            Right.PRINT_HIGHRES to 3,
        )
    }
}
