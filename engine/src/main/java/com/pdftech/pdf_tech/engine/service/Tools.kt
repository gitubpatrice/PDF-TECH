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
 *
 * Un outil et une session analysée vivent dans le même tas : une part fixe en revient à la session, ouverte ou non, et les
 * outils ont le reste (D-062, C1 et C.3.6). Les plafonds d'un outil ne dépendent ainsi jamais de la visionneuse.
 */
internal class Tools(heapBytes: Long) : ToolDispatcher {
    private val sessionHeap = heapBytes / Limits.VIEW_HEAP_DIVISOR
    private val rotate = Limits.ROTATE.forHeap(heapBytes - sessionHeap, Limits.TOOL_HEAP)

    /**
     * Les plafonds d'une session de la visionneuse. Son entrée a ceux de Pivoter : la sonde de chiffrement et la copie réécrite
     * tournent sur la voie des outils, et la détection d'une révision cachée tient dans la part d'une session (C.3.5). Une page
     * a [PAGE_CHARACTERS] caractères, et le calque de ses annotations, [OVERLAY], sur tout tas.
     */
    val sessionLimits = SessionLimits(
        input = rotate,
        analysis = Limits.VIEW.forHeap(sessionHeap, Limits.VIEW_HEAP),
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
        /** Plusieurs fois une page de texte dense ; lus en 1,7 s sur le S9, pour 8 Mio de tas (D-062, D.4.2). */
        private const val PAGE_CHARACTERS = 25_000

        /**
         * Les plus hauts paliers qui s'ouvrent et se dessinent en 600 ms sur le S9, au plafond de pixels (D-062, D.4.2) : mille
         * surlignages d'un mot, 376 ms ; une image de 8 Mio, 522.
         */
        private val OVERLAY = OverlayLimits(annotations = 1_000, bytes = 8L * 1024 * 1024)

        /**
         * Le répartiteur du processus qui l'appelle, `:pdf` en production. ART fixe la limite de son tas au démarrage
         * (`Runtime.maxMemory`), et `:pdf` n'exécute qu'un outil à la fois ([ToolLane]) : elle se lit une fois.
         */
        fun ofThisProcess(): Tools = Tools(Runtime.getRuntime().maxMemory())
    }
}
