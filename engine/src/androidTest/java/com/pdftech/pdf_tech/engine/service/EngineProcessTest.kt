package com.pdftech.pdf_tech.engine.service

import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.StopCause
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
            link.whenStopped { if (!next.isCompleted) next.complete(runBlocking { process.link() }) }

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
     * neuf, trois fois de suite. Le processus arrêté vit peut-être encore, et le système donnerait au lien neuf son
     * binder déjà publié ([EngineConnection.awaitGone]) : son pid serait celui du processus arrêté, ou ne viendrait pas.
     */
    @Test
    fun aLinkAskedRightAfterAStopStartsAFreshEngineEachTime() {
        var link = readyLink()
        repeat(DEATHS) {
            val stopped = engineOf(link).pid()

            link.stop(StopCause.Watchdog)
            link = runBlocking { withTimeout(TIMEOUT_MILLIS) { process.link() } }

            assertThat(engineOf(link).pid()).isNotEqualTo(stopped)
        }
    }

    private fun readyLink(): EngineConnection = runBlocking {
        withTimeout(TIMEOUT_MILLIS) { process.link().also { engineOf(it) } }
    }

    private fun engineOf(link: EngineConnection): IEngineService =
        checkNotNull(runBlocking { link.ready() }) { ":probe n'a pas démarré" }

    private companion object {
        const val TAG = "EngineProcessTest"
        const val USERS = 2
        const val DEATHS = 3
        const val DEATH_MILLIS = 5_000L
    }
}
