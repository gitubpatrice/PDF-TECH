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
 * son bloc. Une demande sans branche ne compile pas.
 */
internal object Tools : ToolDispatcher {
    override fun route(request: ToolRequest<*>): DocumentWork = when (request) {
        is RotatePages -> DocumentWork(
            request,
            Modification(setOf(ModificationKind.ROTATE)),
            Rotate(request.rotation),
            Limits.ROTATE,
        )
    }
}
