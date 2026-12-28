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
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.SessionOpening
import com.pdftech.pdf_tech.engine.client.StopCause
import com.pdftech.pdf_tech.engine.client.stopOrphan
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
     * Le lien suivant ne se lie qu'une fois la mort de `:pdf` vue par Android, que l'arrêté ait encore un usager ou que
     * le dernier soit parti aussitôt, comme après un refus. Lié plus tôt, le service partirait dans le processus mourant,
     * et Android le relancerait quand il veut ([EngineProcess]).
     */
    @Test
    fun theNextLinkBindsOnlyOnceAndroidSawTheDeath() {
        val seenAtBinding = CopyOnWriteArrayList<Int?>()
        val watched = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
                seenAtBinding += pidOf(PROBE)
                return super.bindService(service, connection, flags)
            }
        }
        val process = EngineProcess(watched, service)
        listOf(false, true).forEach { leaves ->
            var use = process.acquire()
            val link = process.link().also { engineOf(it) }
            seenAtBinding.clear()

            link.stop(StopCause.RendererSpoiled)
            if (leaves) {
                use.close()
                use = process.acquire()
            }
            use.use { engineOf(process.link()) }

            assertThat(seenAtBinding).containsExactly(null)
        }
    }

    /**
     * L'ancien lien est délié avant la liaison du neuf, même demandé dans l'avis de mort, que l'ancien donne avant de se
     * délier de lui-même : l'avis est retenu ici jusqu'à la liaison du neuf.
     */
    @Test
    fun aLinkAskedFromTheDeathNoticeBindsOnlyAfterTheOldOneIsUnbound() {
        val events = CopyOnWriteArrayList<String>()
        val rebound = CountDownLatch(2)
        val watched = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
                events += "lié"
                rebound.countDown()
                return super.bindService(service, connection, flags)
            }

            override fun unbindService(connection: ServiceConnection) {
                events += "délié"
                super.unbindService(connection)
            }
        }
        val process = EngineProcess(watched, service)
        process.acquire().use {
            val link = process.link().also { engineOf(it) }
            val next = CompletableDeferred<IEngineService?>()
            link.whenStopped {
                val asked = process.link()
                thread { next.complete(runBlocking { asked.ready() }) }
                rebound.await(DEATH_MILLIS, TimeUnit.MILLISECONDS)
            }

            link.stop(StopCause.Watchdog)

            assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { next.await() } }).isNotNull()
        }

        assertThat(events).containsExactly("lié", "délié", "lié", "délié").inOrder()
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

    /**
     * L'appli délie `:pdf` dès qu'elle apprend un refus : s'il a perdu PdfRenderer (Android 8), il doit alors être déjà
     * arrêté (D-063, A3). Sinon Android le garde en cache, et chaque ouverture suivante y échoue.
     */
    @Test
    fun aSpoiledEngineIsStoppedBeforeTheAppLearnsTheRefusal() {
        val link = readyLink()
        val died = CountDownLatch(1)
        link.whenStopped { died.countDown() }
        val listener = SessionListener(link)
        listener.opening.invokeOnCompletion { use.close() }

        listener.notOpened(JobResult(JobEnd.Refused(listOf(Refusal.Unreadable)), spoilsRenderer = true))

        assertThat(died.await(DEATH_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
        val opening = runBlocking { listener.opening.await() } as SessionOpening.NotOpened
        assertThat(opening.toOutcome()).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
    }

    /**
     * Un `:pdf` d'une vie précédente est mort, pour Android aussi, quand la main revient (D-063, B4). La mort est souvent
     * vue si vite que ne pas l'attendre ne se remarquerait pas : le test compte aussi le regard d'après l'arrêt.
     */
    @Test
    fun anOrphanIsDeadOnceItIsStopped() {
        val orphan = engineOf(process.link()).pid()
        val looks = AtomicInteger()
        val watched = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? {
                if (name == ACTIVITY_SERVICE) looks.incrementAndGet()
                return super.getSystemService(name)
            }
        }

        assertThat(runBlocking { stopOrphan(watched, service) }).isTrue()

        assertThat(pidOf(PROBE)).isNotEqualTo(orphan)
        assertThat(looks.get()).isAtLeast(2)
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
