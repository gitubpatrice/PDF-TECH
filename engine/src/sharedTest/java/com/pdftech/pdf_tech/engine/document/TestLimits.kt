package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.LimitKind

/** Les plafonds des tests qui ne les mesurent pas. */
internal object TestLimits {
    /** Une mémoire de travail sans plafond relatif qui compte (D-060, décision 4) : seule la place la borne. */
    val NO_WORKING_CEILING = Limit(LimitKind.WORKING_BYTES, Long.MAX_VALUE)
}
