package com.pdftech.pdf_tech.engine.client

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Le lien du processus principal avec le service de `:pdf` (§3). Repris de `PdfConnection` de Read Files Tech
 * (3f474a8, `data/viewer/pdf/PdfConnection.kt`, D-016) : lié à sa création ; délié à sa fermeture ou à la mort de
 * `:pdf`, et jamais relié — le système relancerait le service, et l'appli y rouvrirait le même fichier : un plantage
 * en boucle. La tâche suivante crée un lien neuf.
 *
 * Neuf : le pid de `:pdf`, pour que le client puisse l'arrêter (chien de garde, manque de mémoire), et les tâches en
 * cours, prévenues de sa mort.
 */
internal class EngineConnection(context: Context, component: ComponentName) : AutoCloseable {
    private val app = context.applicationContext
    private val connected = CompletableDeferred<IEngineService?>()
    private val unbound = AtomicBoolean(false)
    private val lost = AtomicBoolean(false)
    private val stopListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var service: IEngineService? = null

    @Volatile
    private var pid = 0

    @Volatile
    private var killed = false

    /** `:pdf` s'est arrêté sous ce lien, ou n'a pas démarré : il ne sert plus. */
    val stopped: Boolean get() = lost.get()

    private val death = IBinder.DeathRecipient { lost() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
            try {
                binder.linkToDeath(death, 0)
                val engine = IEngineService.Stub.asInterface(binder)
                service = engine
                connected.complete(engine)
            } catch (expected: RemoteException) {
                lost()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = lost()

        override fun onBindingDied(name: ComponentName?) = lost()

        override fun onNullBinding(name: ComponentName?) = lost()
    }

    init {
        if (!app.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)) lost()
    }

    /**
     * Le service, démarré s'il ne l'était pas ; null si `:pdf` s'est arrêté ou n'a pas démarré à temps. Bloquant au
     * premier appel : il demande son pid à `:pdf`.
     */
    suspend fun ready(): IEngineService? {
        val engine = withTimeoutOrNull(Frontier.START_MILLIS) { connected.await() }
        val usable = engine != null && !stopped && (pid != 0 || learnPid(engine))
        if (!usable) lost()
        return engine.takeIf { usable }
    }

    /** Prévient [action] quand `:pdf` s'arrête, tout de suite s'il l'est déjà. [action] doit supporter deux appels. */
    fun whenStopped(action: () -> Unit): DisposableHandle {
        stopListeners += action
        if (stopped) action()
        return DisposableHandle { stopListeners -= action }
    }

    /** Annule la tâche [id] dans `:pdf`, sans attendre (`oneway`). Rien à faire s'il est déjà arrêté. */
    fun cancel(id: Long) {
        val engine = service?.takeUnless { stopped } ?: return
        try {
            engine.cancel(id)
        } catch (expected: RemoteException) {
            // Mort, `:pdf` est vu par [death]. Vivant, il n'a pas reçu l'annulation : le chien de garde l'arrêtera,
            // ce qu'il ne pourrait plus si ce lien le tenait pour mort.
        }
    }

    /**
     * Arrête `:pdf` (§3) : une tâche annulée qui ne rend pas la main, un tas épuisé. Sa mort arrive ensuite par
     * [death], comme toute autre ; la tâche suivante l'attend ([awaitGone]). Rien à faire si ce lien n'a plus de
     * `:pdf` : son pid pourrait être celui d'un autre.
     */
    fun kill() {
        val target = pid
        if (target == 0 || stopped) return
        killed = true
        Process.killProcess(target)
    }

    /**
     * Si `:pdf` s'est arrêté sous ce lien, ou si le client l'a arrêté : attend que le système ait oublié son processus
     * (borné), puis tient le lien pour arrêté. Un lien neuf créé avant recevrait du système le binder déjà publié du
     * processus mourant, et sa tâche finirait sans avoir tourné. La mort se voit ici avant que le système l'ait traitée
     * (vu sur le Galaxy S9) : la notification de [death] ne suffit pas.
     */
    suspend fun awaitGone() {
        if (!killed && !stopped) return
        withTimeoutOrNull(Frontier.DEATH_NOTICE_MILLIS) {
            while (systemKnows(pid)) delay(POLL_MILLIS)
        }
        lost()
    }

    override fun close() {
        if (!unbound.compareAndSet(false, true)) return
        try {
            app.unbindService(connection)
        } catch (expected: IllegalArgumentException) {
            // bindService a échoué : rien à délier.
        }
    }

    /** Demande son pid à `:pdf` ; faux s'il est mort entre-temps. */
    private fun learnPid(engine: IEngineService): Boolean = try {
        pid = engine.pid()
        true
    } catch (expected: RemoteException) {
        false
    }

    private fun lost() {
        if (!lost.compareAndSet(false, true)) return
        connected.complete(null)
        stopListeners.forEach { it() }
        close()
    }

    /** Le système compte encore [target] parmi les processus de l'appli (les siens seuls lui sont montrés). */
    private fun systemKnows(target: Int): Boolean = target != 0 &&
        app.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.pid == target }

    private companion object {
        const val POLL_MILLIS = 20L
    }
}
