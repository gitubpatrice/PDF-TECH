package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * L'espace de travail d'une tâche : un dossier que l'appli crée dans son cache (`data.work`), le seul endroit où le
 * moteur écrit (R-17), et où l'appli dépose les gros paramètres qu'une transaction ne porte pas (§3).
 *
 * Un nom, jamais un chemin : le moteur le résout lui-même sous le dossier qu'il connaît. Un nom qui pourrait en sortir
 * (`..`, une barre) ne se construit pas, ni d'un côté de la frontière ni de l'autre.
 */
@Parcelize
public data class WorkspaceRef(val name: String) : Parcelable {
    init {
        require(NAME.matches(name)) { "nom d'espace de travail refusé" }
    }

    private companion object {
        val NAME = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
