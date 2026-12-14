package com.pdftech.pdf_tech.engine.write

/**
 * Ce qu'une borne de taille ([WrittenSize], [SavePlan.measure]) doit tenir face à ce qu'elle borne, pour les tests JVM
 * et instrumentés (`src/sharedTest`) : l'écrit ne la dépasse pas, et elle ne dépasse pas [LOOSENESS] fois l'écrit, plus
 * [SLACK_BYTES] (D-059, D-060 décision 7). Une borne démesurée refuserait des documents qui tiennent.
 */
internal object SizeBound {
    private const val LOOSENESS = 3
    private const val SLACK_BYTES = 8L * 1024

    /** Ce qui ne va pas dans [counted], borne de [written] octets écrits ; nul si elle les tient. */
    fun problem(counted: Long, written: Long): String? = when {
        written > counted -> "$written octets écrits, au-delà de la borne de $counted"
        counted > written * LOOSENESS + SLACK_BYTES ->
            "borne de $counted octets, plus de $LOOSENESS fois les $written écrits, plus $SLACK_BYTES"
        else -> null
    }
}
