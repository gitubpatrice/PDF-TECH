package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Le processus `:pdf`, côté appli (D-062, A) : il possède le lien courant ([EngineConnection]), une vie de `:pdf`, que
 * ses usagers se partagent (les tâches, [EngineJobs] ; les sessions de la visionneuse). Un par service, pour toute
 * l'appli.
 *
 * Un usager se déclare ([acquire]) puis se retire ; le lien tient tant qu'il en reste un, et se crée à la première
 * demande ([link]). Après toute mort de `:pdf`, qu'un usager l'ait arrêté ([EngineConnection.stop]) ou non, le lien
 * suivant ne se crée, pour quelque usager que ce soit, qu'une fois :
 * - le processus mort oublié du système ([EngineConnection.awaitGone]) : sinon le système donnerait au lien neuf le
 *   binder du processus mourant ;
 * - l'ancien lien délié ([EngineConnection.close]). D'Android 8 à 10, délier un lien pendant que le service attend son
 *   processus le retire des services à démarrer, que d'autres liens l'attendent ou non (`ActiveServices`,
 *   `removeConnectionLocked`, corrigé sous Android 11) : le lien neuf attendrait jusqu'à `Frontier.START_MILLIS`. Or
 *   l'ancien lien se délie de lui-même à la mort, mais après avoir prévenu ses usagers, dont l'un peut déjà avoir lié
 *   le neuf (D-062, A ; la tâche finie `EngineStopped` après 15,8 s en CI, sous Android 10, D-061 E5).
 * Sinon, la tâche du lien neuf finirait sans avoir tourné.
 */
internal class EngineProcess(context: Context, private val component: ComponentName) {
    private val app = context.applicationContext
    private var current: EngineConnection? = null
    private var users = 0

    /** Un usager de plus, jusqu'à la fermeture de ce qu'il reçoit ; le dernier parti délie `:pdf`. */
    fun acquire(): AutoCloseable {
        synchronized(this) { users++ }
        val released = AtomicBoolean(false)
        return AutoCloseable { if (released.compareAndSet(false, true)) release() }
    }

    /**
     * Le lien courant, s'il peut servir ; sinon un neuf, quand le précédent est oublié du système et délié (voir la
     * classe). Pour un usager déclaré seulement : un lien que nul ne tient ne se délierait jamais.
     */
    suspend fun link(): EngineConnection {
        while (true) {
            val seen = synchronized(this) {
                checkUsed()
                current
            }
            if (seen != null && seen.usable) return seen
            seen?.awaitGone()
            synchronized(this) {
                checkUsed()
                // Un autre usager l'a peut-être déjà remplacé : on reprend le sien, qu'il faudra peut-être attendre.
                if (current === seen) {
                    seen?.close()
                    return EngineConnection(app, component).also { current = it }
                }
            }
        }
    }

    private fun release() {
        val last = synchronized(this) {
            users--
            if (users > 0) null else current.also { current = null }
        }
        last?.close()
    }

    private fun checkUsed() = check(users > 0) { "lien de :pdf demandé sans usager" }
}
