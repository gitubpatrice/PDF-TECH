package com.pdftech.pdf_tech.engine.contract

import android.content.Context
import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.io.File

/**
 * L'espace de travail d'une tâche ou d'une session : un dossier que l'appli crée sous [rootIn], le seul endroit où le
 * moteur écrit (R-17), et où l'appli dépose les gros paramètres qu'une transaction ne porte pas (§3).
 *
 * Un nom, jamais un chemin : chaque processus le résout lui-même sous la racine qu'il connaît ([directoryIn]). Un nom
 * qui pourrait en sortir (`..`, une barre) ne se construit pas, ni d'un côté de la frontière ni de l'autre.
 */
@Parcelize
public data class WorkspaceRef(val name: String) : Parcelable {
    init {
        require(NAME.matches(name)) { "nom d'espace de travail refusé" }
    }

    /** Le dossier de cet espace dans l'appli [context], que l'appli crée avant la demande et efface après (R-21). */
    public fun directoryIn(context: Context): File = File(rootIn(context), name)

    /** Le fichier de la sortie [output], que l'outil a écrite dans cet espace de l'appli [context] ; la porte le publie. */
    public fun outputIn(context: Context, output: OutputFile): File = File(File(directoryIn(context), OUT), output.name)

    public companion object {
        private val NAME = Regex("[A-Za-z0-9_-]{1,64}")

        /** Le dossier des sorties, dans l'espace : le moteur les y écrit, la porte de l'appli les y lit (D-053, D-057). */
        internal const val OUT = "out"

        /**
         * Le dossier des espaces de travail de l'appli [context], que partagent ses processus (§6) : dans
         * `noBackupFilesDir`, hors du cache (D-058). Android vide les caches quand la place manque, et à chaque
         * demande de place d'une appli, la nôtre comprise, en commençant par celles qui dépassent leur quota : il
         * effacerait la copie, les paramètres ou la sortie d'une tâche en cours, et compterait comme place à libérer
         * ce qu'elle occupe (R-20). L'appli purge elle-même les espaces (R-21).
         */
        public fun rootIn(context: Context): File = File(context.noBackupFilesDir, "work")
    }
}
