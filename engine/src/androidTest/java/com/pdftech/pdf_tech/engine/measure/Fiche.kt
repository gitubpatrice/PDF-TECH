package com.pdftech.pdf_tech.engine.measure

/**
 * Les clés de la fiche d'une mesure que le service écrit et que les tests relisent (D-061, E3). Le reste de la fiche
 * n'est lu que par `tools/mesures_pivoter.py`.
 */
internal object Fiche {
    /** L'issue de la tâche est celle de l'oracle ; absente si elle a été annulée ou a planté. */
    const val ADMITTED = "admitted"

    /** L'issue d'une étape, telle quelle, ou [CANCELLED], ou l'erreur qui l'a arrêtée. */
    const val OUTCOME = "outcome"

    const val CANCELLED = "annulée"
}
