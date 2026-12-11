package com.pdftech.pdf_tech.engine.service

import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Le temps du service : l'heure, en millisecondes, et une action à faire plus tard, sur un autre fil que celui qui la
 * demande (l'arrêt d'un orphelin, une progression retenue). Les tests en donnent un qu'ils tiennent.
 */
internal interface ServiceTime {
    fun now(): Long

    fun later(delayMillis: Long, action: () -> Unit)
}

/**
 * Celui de `:pdf` : l'horloge depuis le démarrage (`elapsedRealtime`, qu'un réglage de l'heure ne fait pas reculer),
 * et un seul fil de rendez-vous pour tout le processus, comme celui de la voie ([ToolLane]) : un binder neuf n'en crée
 * pas d'autre.
 */
internal object SystemServiceTime : ServiceTime {
    private val timer: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "pdf-timer").apply { isDaemon = true } }

    override fun now(): Long = SystemClock.elapsedRealtime()

    override fun later(delayMillis: Long, action: () -> Unit) {
        timer.schedule(Runnable { action() }, delayMillis, TimeUnit.MILLISECONDS)
    }
}
