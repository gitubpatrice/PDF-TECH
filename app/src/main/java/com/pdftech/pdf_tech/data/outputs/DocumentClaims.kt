package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import com.pdftech.pdf_tech.data.files.DocumentAccess
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Les documents choisis que l'appli tient (D-063, B4 et E8) : ceux qu'une publication écrit, ceux dont la reprise n'est pas
 * réglée, ceux dont elle garde le contenu d'avant. Un seul geste à la fois sur chacun : deux publications dans le même
 * document s'écraseraient, et remplacer de nouveau un document en suspens prendrait pour original une écriture coupée.
 *
 * [access] garde leur permission, qui dure plus longtemps qu'elle : jusqu'à ce que l'utilisateur ait lu ce qui reste à dire.
 */
@Singleton
class DocumentClaims @Inject constructor(internal val access: DocumentAccess) {
    private val held = ConcurrentHashMap.newKeySet<Uri>()

    /** Vrai si [document] était libre ; il ne l'est plus. */
    internal fun take(document: Uri): Boolean = held.add(document)

    internal fun release(document: Uri) {
        held.remove(document)
    }
}
