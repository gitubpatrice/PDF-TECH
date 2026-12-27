package com.pdftech.pdf_tech.engine.service

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.StopCause
import com.pdftech.pdf_tech.engine.client.stopOrphan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Le processus `:pdf` côté appli et ses usagers (D-062, A) : la cause d'un arrêt, dite à chacun ; le lien suivant,
 * demandé au plus tôt. Le processus du test tient la place de l'appli, `:probe` celle de `:pdf` ([FrontierHarness]).
 */
internal class EngineProcessTest : FrontierHarness() {
    private val process = EngineProcess(context, service)
    private val use = process.acquire()

    @After
    fun release() = use.close()

    /** La première cause demandée est celle que chaque usager reçoit avec la mort, même prévenu après elle. */
    @Test
    fun theFirstCauseOfAStopIsTheOneEveryUserHears() {
        val link = readyLink()
        val heard = CopyOnWriteArrayList<StopCause?>()
        val bothHeard = CountDownLatch(USERS)
        repeat(USERS) {
            link.whenStopped { cause ->
                heard += cause
                bothHeard.countDown()
            }
        }

        link.stop(StopCause.Watchdog)
        link.stop(StopCause.Exhausted)

        assertThat(bothHeard.await(DEATH_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
        link.whenStopped { heard += it }
        assertThat(heard).containsExactly(StopCause.Watchdog, StopCause.Watchdog, StopCause.Watchdog)
    }

    /**
     * Le lien suivant, demandé dès l'avis de mort (le plus tôt qu'un usager puisse le faire : l'ancien lien n'est pas
     * encore délié), part dans un `:pdf` neuf, trois morts de suite en moins d'une minute (D-062, A). D'Android 8 à 10,
     * un ancien lien délié après la liaison du neuf retirerait le service des services à démarrer, et le lien neuf ne
     * serait jamais servi ([EngineProcess]). Le délai de chaque relance, de la mort au lien prêt, est écrit au journal.
     */
    @Test
    fun aLinkAskedFromTheDeathNoticeStartsAFreshEngineEachTime() {
        var link = readyLink()
        val relaunches = mutableListOf<Long>()
        repeat(DEATHS) {
            val pid = checkNotNull(pidOf(PROBE))
            val next = CompletableDeferred<EngineConnection>()
            link.whenStopped { if (!next.isCompleted) next.complete(process.link()) }

            val killed = SystemClock.elapsedRealtime()
            Process.killProcess(pid)
            link = runBlocking { withTimeout(TIMEOUT_MILLIS) { next.await() } }

            assertThat(runBlocking { link.ready() }).isNotNull()
            relaunches += SystemClock.elapsedRealtime() - killed
            assertThat(pidOf(PROBE)).isNotEqualTo(pid)
        }
        Log.i(TAG, "relances après une mort, en ms : $relaunches")
    }

    /**
     * Le lien suivant, demandé aussitôt que le client a arrêté `:pdf` (chien de garde, tas épuisé), part dans un `:pdf`
     * neuf, trois fois de suite. Le processus arrêté vit peut-être encore : tant que l'ancien lien tient le service, le
     * système donne au lien neuf son binder déjà publié ([EngineProcess]), dont le pid est celui du processus arrêté,
     * ou ne vient pas.
     */
    @Test
    fun aLinkAskedRightAfterAStopStartsAFreshEngineEachTime() {
        var link = readyLink()
        repeat(DEATHS) {
            val stopped = engineOf(link).pid()

            link.stop(StopCause.Watchdog)
            link = process.link()

            assertThat(engineOf(link).pid()).isNotEqualTo(stopped)
        }
    }

    /**
     * Le dernier usager parti, un usager qui arrive pendant la déliaison l'attend, et ne lie le sien qu'après (D-063,
     * A3). L'ordre inverse est celui qu'aucun Android ne sert à coup sûr ([EngineProcess]).
     */
    @Test
    fun aUserWhoArrivesDuringTheUnbindingBindsOnlyAfterIt() {
        val events = CopyOnWriteArrayList<String>()
        val unbinding = CountDownLatch(1)
        val slowToUnbind = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
                events += "lié"
                return super.bindService(service, connection, flags)
            }

            override fun unbindService(connection: ServiceConnection) {
                unbinding.countDown()
                Thread.sleep(UNBINDING_MILLIS)
                super.unbindService(connection)
                events += "délié"
            }
        }
        val process = EngineProcess(slowToUnbind, service)
        val last = process.acquire()
        engineOf(process.link())

        val leaving = thread { last.close() }
        assertThat(unbinding.await(DEATH_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
        process.acquire().use { engineOf(process.link()) }
        leaving.join()

        assertThat(events).containsExactly("lié", "délié", "lié", "délié").inOrder()
    }

    /**
     * Un lien délié n'arrête plus `:pdf` : le système l'a gardé, et un autre lien s'en sert (D-063, A3). Un second
     * [EngineProcess] tient ici la place de ce lien suivant, pour que `:probe` soit à coup sûr le même processus.
     */
    @Test
    fun aLateStopOfAnUnboundLinkSparesTheEngineAnotherLinkUses() {
        val late = readyLink()
        val next = EngineProcess(context, service)
        next.acquire().use {
            val link = next.link()
            val pid = engineOf(link).pid()
            val died = CountDownLatch(1)
            link.whenStopped { died.countDown() }
            assertThat(engineOf(late).pid()).isEqualTo(pid)

            use.close()
            late.stop(StopCause.Watchdog)

            assertThat(died.await(SPARED_MILLIS, TimeUnit.MILLISECONDS)).isFalse()
            assertThat(engineOf(link).pid()).isEqualTo(pid)
        }
    }

    /** Un `:pdf` d'une vie précédente est mort, pour Android aussi, quand la main revient (D-063, B4). */
    @Test
    fun anOrphanIsDeadOnceItIsStopped() {
        val orphan = engineOf(process.link()).pid()

        assertThat(runBlocking { stopOrphan(context, service) }).isTrue()

        assertThat(pidOf(PROBE)).isNotEqualTo(orphan)
    }

    private fun readyLink(): EngineConnection = process.link().also { engineOf(it) }

    private fun engineOf(link: EngineConnection): IEngineService =
        checkNotNull(runBlocking { link.ready() }) { ":probe n'a pas démarré" }

    private companion object {
        const val TAG = "EngineProcessTest"
        const val USERS = 2
        const val DEATHS = 3

        /** Assez pour qu'un usager qui n'attendrait pas la déliaison se lie avant sa fin. */
        const val UNBINDING_MILLIS = 500L

        /** Assez pour que l'avis d'une mort arrive : il suit l'arrêt de quelques dizaines de millisecondes. */
        const val SPARED_MILLIS = 1_000L
    }
}
