package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.wire
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason

/**
 * L'analyse d'une session (D-062, B.4), sur le fil de la session, une fois `opened` envoyé : la première page se montre
 * sans l'attendre (point 1). Son issue, `analysed` ou `renderOnly`, part une fois vers [listener], et seulement si la
 * session est encore ouverte ([open]) : fermée, sa libération suit sur le même fil, et `released` reste le dernier
 * appel.
 *
 * Pas demandée ([asked]), la session est aussitôt `RenderOnly(NOT_ASKED)` (point 2), sans rien lire. Demandée, elle
 * n'est pas encore faite : la session reste `Analysing` (« Conception du contrat de l'analyse »).
 */
internal class SessionAnalysis(
    private val asked: Boolean,
    private val listener: ISessionListener,
    private val open: () -> Boolean,
) {
    fun run() {
        if (!asked) renderOnly(RenderOnlyReason.NOT_ASKED)
    }

    private fun renderOnly(reason: RenderOnlyReason) {
        if (open()) sent { listener.renderOnly(reason.wire) }
    }
}
