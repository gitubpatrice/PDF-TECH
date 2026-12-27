package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Le processus `:pdf`, côté appli (D-062, A) : il possède le lien courant ([EngineConnection]), une vie de `:pdf`, que
 * ses usagers se partagent (les tâches, [EngineJobs] ; les sessions de la visionneuse). Un par service, pour toute
 * l'appli.
 *
 * Un usager se déclare ([acquire]) puis se retire ; le lien tient tant qu'il en reste un, et se crée à la première
 * demande ([link]). Après toute mort de `:pdf`, qu'un usager l'ait arrêté ([EngineConnection.stop]) ou non, le lien
 * suivant ne se lie, pour quelque usager que ce soit, qu'une fois l'ancien délié ([EngineConnection.close]), et la mort
 * vue par Android ([awaitDeath]). Le système demande la déliaison pour deux raisons (`ActiveServices`, relu dans les
 * sources d'Android 8, 10 et 14) :
 * - délier le dernier lien d'un service le détruit, et le système en oublie le binder publié
 *   (`bringDownServiceLocked`) : le lien neuf fait démarrer un service neuf. Tant qu'un ancien lien le tient, un lien
 *   neuf reçoit ce binder, même si son processus vient d'être arrêté (vu sur le Galaxy S9 et l'API 34) ;
 * - d'Android 8 à 10, délier un lien pendant que le service attend son processus le retire des services à démarrer,
 *   que d'autres liens l'attendent ou non (`removeConnectionLocked`, corrigé sous Android 11) : le lien neuf attendrait
 *   jusqu'à `Frontier.START_MILLIS`. Or l'ancien lien se délie de lui-même à la mort, mais après avoir prévenu ses
 *   usagers, dont l'un peut déjà demander le neuf (vu en CI sous Android 10 : D-061, E5).
 * Et l'attente de la mort pour une troisième : lié avant, le service neuf part dans le processus mourant, et le
 * système le relance comme un service planté, 1 à 4 s plus tard, davantage si d'autres attendent aussi (33 s vues sur
 * le Galaxy S9, plus que `Frontier.START_MILLIS`).
 * Sinon, la tâche du lien neuf finirait sans avoir tourné.
 */
internal class EngineProcess(context: Context, private val component: ComponentName) {
    private val app = context.applicationContext
    private var current: EngineConnection? = null
    private var users = 0

    /** Le dernier `:pdf` arrêté sous un de ses liens, même si son dernier usager est parti depuis. */
    private var ended = NO_PROCESS

    // Un point de départ au hasard : un `:pdf` qui survivrait au processus principal ne confond pas deux demandes.
    private val ids = AtomicLong(Random.nextLong())

    /**
     * Un identifiant neuf, pour une tâche ou l'ouverture d'une session : `:pdf` les annule par lui, dans une même table
     * (`IEngineService.cancel`).
     */
    fun newId(): Long = ids.incrementAndGet()

    /** Un usager de plus, jusqu'à la fermeture de ce qu'il reçoit ; le dernier parti délie `:pdf`. */
    @Synchronized
    fun acquire(): AutoCloseable {
        users++
        val released = AtomicBoolean(false)
        return AutoCloseable { if (released.compareAndSet(false, true)) release() }
    }

    /**
     * Le lien courant, s'il peut servir ; sinon un neuf, l'ancien délié (voir la classe) : il se lie à la première
     * demande. Pour un usager déclaré seulement : un lien que nul ne tient ne se délierait jamais.
     */
    @Synchronized
    fun link(): EngineConnection {
        check(users > 0) { "lien de :pdf demandé sans usager" }
        current?.let { if (it.usable) return it }
        unbind()
        return EngineConnection(app, component, previous = ended).also { current = it }
    }

    /** Délié sous le verrou : un usager qui arrive pendant la déliaison l'attend, et ne lie le sien qu'après ([link]). */
    @Synchronized
    private fun release() {
        users--
        if (users > 0) return
        unbind()
    }

    private fun unbind() {
        val old = current ?: return
        old.close()
        if (old.ended != NO_PROCESS) ended = old.ended
        current = null
    }
}
