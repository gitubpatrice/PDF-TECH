package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.pages.Rotate

/**
 * Le répartiteur réel (R-07, D-060 décision 9) : chaque demande, son outil, ce que la garde en juge et les plafonds de
 * son bloc, à la mesure d'un tas de [heapBytes] octets (D-061, E3.5). Une demande sans branche ne compile pas.
 */
internal class Tools(heapBytes: Long) : ToolDispatcher {
    private val rotate = Limits.ROTATE.forHeap(heapBytes)

    /**
     * Les plafonds d'une session de la visionneuse, PROVISOIRES : la partie C mesure les siens, et retranche leur réserve
     * du tas des outils. D'ici là, un outil et une session analysée, chacun à son plafond, peuvent manquer de mémoire
     * ensemble. Son entrée a ceux de Pivoter, au même tas ; son analyse, ceux de Pivoter sur le sixième du tas, la valeur
     * prudente de C1 ; une page, [PAGE_CHARACTERS] ; le calque de ses annotations, [OVERLAY].
     */
    val sessionLimits = SessionLimits(
        input = rotate,
        analysis = Limits.ROTATE.forHeap(heapBytes / ANALYSIS_HEAP_SHARE),
        pageCharacters = PAGE_CHARACTERS,
        overlay = OVERLAY,
    )

    override fun route(request: ToolRequest<*>): DocumentWork = when (request) {
        is RotatePages -> DocumentWork(
            request,
            Modification(setOf(ModificationKind.ROTATE)),
            Rotate(request.rotation),
            rotate,
        )
    }

    companion object {
        /** La part du tas que prennent, provisoirement, les plafonds de l'analyse d'une session ([sessionLimits]). */
        private const val ANALYSIS_HEAP_SHARE = 6

        /** Bien plus qu'une page de texte dense, une dizaine de milliers ; provisoire, aucune mesure ne le fixe encore. */
        private const val PAGE_CHARACTERS = 50_000

        /** Provisoire aussi : le premier palier de chaque mesure de D.4.2. */
        private val OVERLAY = OverlayLimits(annotations = 250, bytes = 2L * 1024 * 1024)

        /**
         * Le répartiteur du processus qui l'appelle, `:pdf` en production. ART fixe la limite de son tas au démarrage
         * (`Runtime.maxMemory`), et `:pdf` n'exécute qu'un outil à la fois ([ToolLane]) : elle se lit une fois.
         */
        fun ofThisProcess(): Tools = Tools(Runtime.getRuntime().maxMemory())
    }
}
