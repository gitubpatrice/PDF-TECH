package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable

/**
 * Une demande à un outil (D-052) : une classe par outil, qui dit ce qu'il lui faut et le type de ce qu'il rend. Le
 * service la répartit par un `when` exhaustif, sans branche `else` (R-07) : une demande sans outil ne compile pas.
 *
 * Rien de gros n'y voyage : une transaction Binder partage un tampon d'un Mio avec toutes celles du processus. Les gros
 * paramètres (blocs de « Créer un PDF », traits, valeurs d'un formulaire) s'écrivent dans l'espace de travail, et la
 * demande les nomme (§3).
 */
public sealed interface ToolRequest<out V : ToolValue> : Parcelable {
    /** Les entrées, que l'outil demande une à une à l'appli au moment de les lire. */
    public val inputs: List<InputRef>

    public val workspace: WorkspaceRef

    /** La classe de ce que l'outil rend : le Binder efface le type, le client le vérifie à la réception. */
    public val valueType: Class<out V>
}

/**
 * Une demande à un outil qui modifie un document (D-056, D-057) : le moteur en copie l'entrée, l'ouvre avec [password],
 * lit ses faits et le juge à `check`, puis de nouveau à `run`, avant de le confier à l'outil
 * (docs/03-ARCHITECTURE.md §5 et §6). Il rend le document modifié, une sortie.
 */
public sealed interface DocumentRequest : ToolRequest<Outputs> {
    /** Le document à modifier, seule entrée de la demande. */
    public val input: InputRef

    /** Le mot de passe qui l'ouvre ; nul s'il n'en a pas, ou si l'utilisateur n'en a pas encore donné (R-16). */
    public val password: Password?

    override val inputs: List<InputRef> get() = listOf(input)
}
