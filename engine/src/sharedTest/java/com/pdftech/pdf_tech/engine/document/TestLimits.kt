package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.LimitKind

/** Les plafonds des tests qui ne les mesurent pas. */
internal object TestLimits {
    /** Une mémoire de travail sans plafond relatif qui compte (D-060, décision 4) : seule la place la borne. */
    val NO_WORKING_CEILING = Limit(LimitKind.WORKING_BYTES, Long.MAX_VALUE)

    /** Les plafonds de Pivoter ([Limits.ROTATE]), sauf ceux que le test resserre. */
    fun tightened(inputBytes: Long = Limits.ROTATE.inputBytes.ceiling, objects: Long = Limits.ROTATE.objects.ceiling) =
        ToolLimits(
            inputBytes = inputBytes,
            encryptedInputBytes = minOf(inputBytes, Limits.ROTATE.encryptedInputBytes.ceiling),
            objects = objects,
            pages = Limits.ROTATE.pages.ceiling,
            revisionBytes = Limits.ROTATE.revisionBytes.ceiling,
            working = Limits.ROTATE.working,
        )
}
