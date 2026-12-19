package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition

/**
 * Attend sur [this], sous son verrou, tant que [blocked] le dit : au plus [waitMillis], et tant que [cancelled] ne dit
 * pas l'attente annulée. Un réveil (`signalAll`) fait relire l'un et l'autre. L'attente d'une place, de session
 * ([SessionSlots]) ou analysée ([AnalysedPlace]) : la même boucle, un autre blocage.
 */
internal inline fun Condition.awaitWhile(waitMillis: Long, cancelled: () -> Boolean, blocked: () -> Boolean) {
    var left = TimeUnit.MILLISECONDS.toNanos(waitMillis)
    while (blocked() && left > 0 && !cancelled()) left = awaitNanos(left)
}
