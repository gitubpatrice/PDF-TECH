package com.pdftech.pdf_tech.engine.service

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Le fil de la voie « outil » (§3) : une tâche à la fois dans le processus, dans une file double (D-062, B.5, point 4).
 * Les tâches d'une session de la visionneuse ([executeFirst] : sa sonde de chiffrement, sa copie réécrite) passent
 * avant les tâches en file au bout ([execute] : les outils, et ce qui se fait entre deux tâches) ; la première page
 * n'attend ainsi que la tâche en cours, que la priorité ne préempte pas. Chaque file sert dans l'ordre d'arrivée.
 *
 * Un outil n'attend donc, de plus qu'avant, que les tâches de session en file : au plus deux sessions
 * (`Frontier.MAX_SESSIONS`), dont chacune attend la fin de sa tâche avant d'en donner une autre.
 */
internal class ToolThread(name: String) {
    private val lock = ReentrantLock()
    private val queued = lock.newCondition()
    private val sessions = ArrayDeque<Runnable>()
    private val tools = ArrayDeque<Runnable>()

    init {
        // Démon : il ne retient pas un processus qui finit, celui des tests JVM ; `:pdf`, lui, finit par son arrêt.
        thread(name = name, isDaemon = true) {
            while (true) next().run()
        }
    }

    /** [task] au bout de la file, après toute tâche déjà en file. */
    fun execute(task: Runnable) = enqueue(tools, task)

    /** [task] avant toute tâche en file au bout, après les tâches de session déjà en file. */
    fun executeFirst(task: Runnable) = enqueue(sessions, task)

    private fun enqueue(queue: ArrayDeque<Runnable>, task: Runnable) = lock.withLock {
        queue.addLast(task)
        queued.signal()
    }

    /** La tâche suivante, attendue s'il n'y en a pas : une tâche de session d'abord. */
    private fun next(): Runnable = lock.withLock {
        var task = sessions.removeFirstOrNull() ?: tools.removeFirstOrNull()
        while (task == null) {
            queued.await()
            task = sessions.removeFirstOrNull() ?: tools.removeFirstOrNull()
        }
        task
    }
}
