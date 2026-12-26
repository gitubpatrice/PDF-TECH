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
 * Une ouverture de session tient la voie de sa première tâche à sa fin ([hold] ; B.5.3, point 3) : aucune tâche d'outil
 * n'y commence entre sa sonde et sa copie. Un outil attend donc, de plus qu'avant, les ouvertures qui tiennent la voie :
 * jamais plus de deux à la fois (`Frontier.MAX_SESSIONS`), chacune bornée par le chien de garde d'une ouverture
 * abandonnée. Des ouvertures qui se chevaucheraient sans fin le feraient attendre d'autant : la visionneuse n'en ouvre qu'à
 * la demande de l'utilisateur ; une appli qui en ouvrirait d'elle-même (des vignettes) devrait borner cette attente.
 */
internal class ToolThread(name: String) {
    private val lock = ReentrantLock()
    private val queued = lock.newCondition()
    private val sessions = ArrayDeque<Runnable>()
    private val tools = ArrayDeque<Runnable>()

    // Les ouvertures qui tiennent la voie ; lu et écrit sous [lock].
    private var holds = 0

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

    /**
     * Tient la voie jusqu'à la fermeture de ce qui est rendu, à fermer une fois, sur tout chemin : aucune tâche d'outil
     * n'y commence, les tâches de session si. La tâche en cours finit. Rien n'attend ici.
     */
    fun hold(): AutoCloseable {
        lock.withLock { holds++ }
        var released = false
        return AutoCloseable {
            lock.withLock {
                check(!released) { "voie rendue deux fois" }
                released = true
                holds--
                queued.signal()
            }
        }
    }

    private fun enqueue(queue: ArrayDeque<Runnable>, task: Runnable) = lock.withLock {
        queue.addLast(task)
        queued.signal()
    }

    /** La tâche suivante, attendue s'il n'y en a pas : une tâche de session d'abord, un outil si la voie est libre. */
    private fun next(): Runnable = lock.withLock {
        var task = nextQueued()
        while (task == null) {
            queued.await()
            task = nextQueued()
        }
        task
    }

    private fun nextQueued(): Runnable? = sessions.removeFirstOrNull() ?: tools.takeIf { holds == 0 }?.removeFirstOrNull()
}
