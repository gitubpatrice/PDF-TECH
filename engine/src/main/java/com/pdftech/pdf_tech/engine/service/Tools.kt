package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.pages.Rotate

/**
 * Le répartiteur réel (R-07, D-060 décision 9) : chaque demande, son outil, ce que la garde en juge et les plafonds de
 * son bloc, à la mesure d'un tas de [heapBytes] octets (D-061, E3.5). Une demande sans branche ne compile pas.
 */
internal class Tools(heapBytes: Long) : ToolDispatcher {
    private val rotate = Limits.ROTATE.forHeap(heapBytes)

    /**
     * Les plafonds d'une session de la visionneuse au même tas, dont seule compte la taille d'une entrée copiée (D-062,
     * B5.1) : ceux de Pivoter, jusqu'à ce que la partie C fixe les siens.
     */
    val sessionLimits: ToolLimits get() = rotate

    override fun route(request: ToolRequest<*>): DocumentWork = when (request) {
        is RotatePages -> DocumentWork(
            request,
            Modification(setOf(ModificationKind.ROTATE)),
            Rotate(request.rotation),
            rotate,
        )
    }

    companion object {
        /**
         * Le répartiteur du processus qui l'appelle, `:pdf` en production. ART fixe la limite de son tas au démarrage
         * (`Runtime.maxMemory`), et `:pdf` n'exécute qu'un outil à la fois ([ToolLane]) : elle se lit une fois.
         */
        fun ofThisProcess(): Tools = Tools(Runtime.getRuntime().maxMemory())
    }
}
