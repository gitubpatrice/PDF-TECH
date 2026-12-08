package com.pdftech.pdf_tech.engine.contract

/**
 * Un droit que le chiffrement standard accorde ou refuse à qui ouvre avec le mot de passe utilisateur
 * (ISO 32000-1 §7.6.3.2, tableau 22) : un code, que l'interface traduit quand un refus le nomme (R-23).
 */
public enum class DocumentRight {
    PRINT,
    MODIFY_OTHER,
    EXTRACT,
    MODIFY_ANNOTATION,
    MODIFY_FORM,
    ACCESSIBILITY,
    MODIFY_ASSEMBLY,
    PRINT_HIGHRES,
}

/**
 * Ce qu'une signature permet encore au document : la certification de son auteur (DocMDP, ISO 32000-1 §12.8.2.2,
 * tableau 254), ou une signature d'approbation qui le verrouille (`/Lock /P`, PDF 2.0). Les mêmes trois niveaux.
 */
public enum class AllowedChanges {
    /** P = 1 : aucune modification. */
    NONE,

    /** P = 2 : remplir les formulaires (et signer). */
    FORM_FILLING,

    /** P = 3 : remplir, signer et annoter. */
    FORM_FILLING_AND_ANNOTATIONS,
}
