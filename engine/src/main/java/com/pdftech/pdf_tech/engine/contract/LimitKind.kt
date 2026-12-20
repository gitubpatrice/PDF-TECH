package com.pdftech.pdf_tech.engine.contract

/**
 * Ce qu'un plafond du moteur borne (R-13, D-060, décisions 3 et 4) : ce que le téléphone peut traiter sans s'épuiser. Un
 * document qui le dépasse est refusé, [Refusal.TooLarge]. L'appli dit la valeur des trois premiers ; des autres, que le
 * fichier est trop complexe pour ce téléphone : leur valeur ne parle pas à l'utilisateur.
 */
public enum class LimitKind {
    /** La taille du fichier, en octets. */
    INPUT_BYTES,

    /** La taille d'un fichier chiffré, en octets : PdfBox lit chaque flux chiffré entier en mémoire pour le déchiffrer. */
    ENCRYPTED_INPUT_BYTES,

    /** Les pages que l'outil parcourt, comptées comme PdfRenderer les affiche. */
    PAGES,

    /** Les objets que PdfBox peut créer en analysant le fichier. */
    OBJECTS,

    /**
     * La mémoire de travail de PdfBox, en octets, relative à la taille du fichier : un flux de quelques Ko peut se
     * décoder en gigaoctets (D-060, décision 4).
     */
    WORKING_BYTES,

    /** La révision d'un ajout incrémental, en octets : `COSWriter` la tient en mémoire avant de l'écrire. */
    REVISION_BYTES,

    /**
     * La copie réécrite d'un document que la visionneuse montre par elle (D-062, B.5.3), en octets : ce qu'elle
     * écrirait au plus sur le disque.
     */
    REWRITTEN_BYTES,
}
