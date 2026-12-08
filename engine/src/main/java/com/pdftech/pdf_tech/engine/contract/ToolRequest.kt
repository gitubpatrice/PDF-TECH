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
