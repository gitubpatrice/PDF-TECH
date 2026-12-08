package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** Ce qu'un outil rend quand il a fini (D-052). */
public sealed interface ToolValue : Parcelable

/**
 * Les fichiers qu'un outil a écrits dans son espace de travail, que la porte de l'appli publie ensuite (D-053) :
 * plusieurs pour Diviser, Exporter les pages ou Extraire les images, un seul pour la plupart.
 */
@Parcelize
public data class Outputs(val files: List<OutputFile>) : ToolValue {
    init {
        require(files.isNotEmpty()) { "aucune sortie" }
    }
}

/**
 * Un fichier écrit par le moteur dans l'espace de travail. [name] est un nom de travail, choisi par le moteur ; celui
 * que l'utilisateur verra, c'est la porte qui le donne. Un nom qui sortirait de l'espace de travail ne se construit
 * pas : la porte peut le résoudre sans le relire.
 */
@Parcelize
public data class OutputFile(val name: String, val kind: OutputKind) : Parcelable {
    init {
        require(NAME.matches(name)) { "nom de sortie refusé" }
    }

    private companion object {
        // Ni barre, ni point en tête : ni « .. », ni fichier caché, ni « .part » de travail.
        val NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")
    }
}

public enum class OutputKind {
    PDF,
    IMAGE,
    TEXT,
}
