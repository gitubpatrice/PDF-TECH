package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.TimeUnit

/**
 * Les millisecondes que prend [block] : l'attente d'une place, mesurée par les tests de [SessionSlots] et
 * d'[AnalysedPlace], et par ceux de l'analyse d'une session qui l'attend.
 */
internal inline fun elapsedMillis(block: () -> Unit): Long {
    val start = System.nanoTime()
    block()
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
}
