package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Le lien du processus principal avec le service de `:pdf` (§3). Repris de `PdfConnection` de Read Files Tech
 * (3f474a8, `data/viewer/pdf/PdfConnection.kt`, D-016) : lié à sa création ; délié à sa fermeture ou à la mort de
 * `:pdf`, et jamais relié — le système relancerait le service, et l'appli y rouvrirait le même fichier : un plantage
 * en boucle. La tâche suivante crée un lien neuf.
 *
 * Neuf : le pid de `:pdf`, pour que le client puisse l'arrêter (chien de garde, manque de mémoire), et ses usagers,
 * prévenus de sa mort avec sa cause. Un lien est une vie de `:pdf` ; [EngineProcess] les enchaîne.
 */
internal class EngineConnection(context: Context, component: ComponentName) : AutoCloseable {
    private val app = context.applicationContext
    private val connected = CompletableDeferred<IEngineService?>()
    private val lost = AtomicBoolean(false)
    private val cause = AtomicReference<StopCause?>(null)
    private val stopListeners = CopyOnWriteArrayList<(StopCause?) -> Unit>()
    private val unbinding = Any()
    private var unbound = false

    @Volatile
    private var service: IEngineService? = null

    @Volatile
    private var pid = 0

    /** `:pdf` s'est arrêté sous ce lien, ou n'a pas démarré : il ne sert plus. */
    val stopped: Boolean get() = lost.get()

    /** Ni arrêté, ni en passe de l'être ([stop]) : une tâche peut y partir. */
    val usable: Boolean get() = !stopped && cause.get() == null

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
        val reached = engine != null && !stopped && (pid != 0 || learnPid(engine))
        if (!reached) lost()
        return engine.takeIf { reached }
    }

    /**
     * Confie une demande à `:pdf` ([call] : une tâche, l'ouverture d'une session), démarré s'il ne l'était pas ; faux
     * s'il est arrêté, ou s'arrête avant de l'avoir admise.
     */
    suspend fun submit(call: (IEngineService) -> Unit): Boolean {
        val engine = ready() ?: return false
        return try {
            call(engine)
            true
        } catch (expected: RemoteException) {
            false
        }
    }

    /**
     * Prévient [action] quand `:pdf` s'arrête, tout de suite s'il l'est déjà, avec la cause de l'arrêt que le client a
     * demandé ([stop]) ; nulle s'il est mort de lui-même. [action] doit supporter deux appels.
     */
    fun whenStopped(action: (StopCause?) -> Unit): DisposableHandle {
        stopListeners += action
        if (stopped) action(cause.get())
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
     * Arrête `:pdf` pour [cause] (§3 ; D-062, A2) : la première cause l'emporte, et c'est elle que chaque usager
     * reçoit avec la mort ([whenStopped]) ; une seconde ne fait rien. La mort arrive ensuite par [death], comme toute
     * autre ; le lien suivant n'attend pas qu'elle arrive ([EngineProcess]). Rien à faire si ce lien n'a plus de
     * `:pdf` : mort, son pid pourrait être celui d'un autre ; délié, `:pdf` vit encore, en cache, et c'est celui du
     * lien suivant qu'on tuerait (D-063, A3). Sous le verrou de la déliaison, pour qu'elle ne passe pas entre les deux.
     */
    fun stop(cause: StopCause) {
        synchronized(unbinding) {
            val target = pid
            val gone = target == 0 || stopped || unbound
            if (gone || !this.cause.compareAndSet(null, cause)) return
            Process.killProcess(target)
        }
    }

    /**
     * Délie le lien. Quand un appel rend la main, quel qu'il soit, le système a reçu la déliaison : un appel qui arrive
     * pendant celle d'un autre fil (l'avis de mort, [lost]) l'attend. [EngineProcess] en a besoin avant de lier un lien
     * neuf.
     */
    override fun close() {
        synchronized(unbinding) {
            if (unbound) return
            unbound = true
            try {
                app.unbindService(connection)
            } catch (expected: IllegalArgumentException) {
                // bindService a échoué : rien à délier.
            }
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
        stopListeners.forEach { it(cause.get()) }
        close()
    }
}
