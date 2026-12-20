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
     * Les plafonds de ce qu'une session de la visionneuse lit de son entrée avant PdfRenderer, au même tas : la copie
     * d'un tube (D-062, B5.1), la sonde de chiffrement et la détection d'une révision cachée (B.5). Ceux de Pivoter,
     * jusqu'à ce que la partie C fixe les siens.
     */
    val sessionLimits: ToolLimits get() = rotate

    /**
     * Les plafonds de l'analyse d'une session (D-062, B.4, point 4) : ceux de Pivoter sur le sixième du tas, la valeur
     * prudente de C1. PROVISOIRES : la partie C mesure ceux de la visionneuse, et retranche leur réserve du tas des
     * outils. D'ici là, un outil et une session analysée, chacun à son plafond, peuvent manquer de mémoire ensemble.
     */
    val analysisLimits: ToolLimits = Limits.ROTATE.forHeap(heapBytes / ANALYSIS_HEAP_SHARE)

    override fun route(request: ToolRequest<*>): DocumentWork = when (request) {
        is RotatePages -> DocumentWork(
            request,
            Modification(setOf(ModificationKind.ROTATE)),
            Rotate(request.rotation),
            rotate,
        )
    }

    companion object {
        /** La part du tas que prennent, provisoirement, les plafonds de l'analyse d'une session ([analysisLimits]). */
        private const val ANALYSIS_HEAP_SHARE = 6

        /**
         * Le répartiteur du processus qui l'appelle, `:pdf` en production. ART fixe la limite de son tas au démarrage
         * (`Runtime.maxMemory`), et `:pdf` n'exécute qu'un outil à la fois ([ToolLane]) : elle se lit une fois.
         */
        fun ofThisProcess(): Tools = Tools(Runtime.getRuntime().maxMemory())
    }
}
