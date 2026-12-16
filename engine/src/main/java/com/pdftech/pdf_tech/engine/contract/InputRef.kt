package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Une entrée d'une demande, par sa place dans la liste que l'appli a choisie. Le moteur ne sait jamais où elle vit :
 * il demande à l'appli de l'ouvrir au moment où il la lit, par la source d'entrées de la tâche
 * (docs/03-ARCHITECTURE.md §3), et reçoit un descripteur qu'il ne fait que lire.
 */
@Parcelize
public data class InputRef(val index: Int) : Parcelable {
    init {
        require(index >= 0) { "index d'entrée négatif : $index" }
    }
}

/** Pourquoi l'appli n'a pas pu ouvrir une entrée que le moteur lui demandait. */
public enum class InputProblem {
    /** Le document n'est plus là où l'appli le connaissait. */
    NOT_FOUND,

    /** L'appli n'a plus le droit de le lire : la permission donnée par le sélecteur a été retirée. */
    ACCESS_LOST,

    /** Il est là, l'accès tient, mais l'ouvrir a échoué. */
    OPEN_FAILED,

    /**
     * Ouvert, il ne s'est pas lu : support retiré, fournisseur qui ne répond plus (docs/03-ARCHITECTURE.md §7). Le
     * fichier n'est pas en cause : ce n'est pas un refus du document.
     */
    READ_FAILED,
}
