package com.pdftech.pdf_tech.engine.service

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.EngineSessions
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.SessionOpening
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageRender
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.PixelRect
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.Corpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Les sessions de la visionneuse d'un processus à l'autre (D-062, B.1) : le processus du test tient la place de
 * l'appli, `:probe` celle de `:pdf`, avec le vrai binder du service et le vrai PdfRenderer, que [ProbeRaster] ralentit
 * à la demande. Les places des sessions valent pour `:probe` entier : ce qu'un test ouvre, [closeAll] le ferme et en
 * attend la fin, pour que le suivant les trouve libres.
 */
internal class SessionTest : FrontierHarness() {
    private val sessions = EngineSessions(EngineProcess(context, service), Dispatchers.IO, scope, GRACE_MILLIS)
    private val opened = CopyOnWriteArrayList<Session>()

    @After
    fun closeAll() {
        opened.forEach(Session::close)
        opened.forEach(::ended)
    }

    /** Chaque page se rend comme PdfRenderer la dessine : sa taille, et chacun de ses pixels (B7). */
    @Test
    fun eachPageRendersAsPdfRendererDrawsIt() {
        val file = Corpus.file(SAME_TERMS)
        val sizes = pageSizesOf(file)
        val session = open(file)

        assertThat(session.pages).isEqualTo(sizes.size)
        assertThat(session.firstPage).isEqualTo(sizes.first())
        repeat(session.pages) { page ->
            val rendered = render(session, page, FRAME) as Rendering.Rendered
            assertThat(rendered.page).isEqualTo(sizes[page])
            assertThat(rendered.image.sameAs(reference(file, page, FRAME))).isTrue()
        }
    }

    /** Une région rend cette partie de la page seule, à sa place (B7). */
    @Test
    fun aRegionRendersThatPartOfThePage() {
        val session = open()
        val expected = reference(document, 0, REGION)
        assertThat(expected.hasInk()).isTrue()

        val rendered = render(session, 0, REGION) as Rendering.Rendered

        assertThat(rendered.image.width to rendered.image.height).isEqualTo(REGION_WIDTH to REGION_HEIGHT)
        assertThat(rendered.image.sameAs(expected)).isTrue()
    }

    /** Fermer deux fois finit la session une fois, sans perte ; elle ne rend plus rien, et sa place se rend (B2). */
    @Test
    fun closingTwiceEndsTheSessionOnce() {
        val session = open()

        session.close()
        session.close()

        assertThat(ended(session)).isEqualTo(SessionState.Ended(null))
        assertThat(render(session, 0, FRAME)).isEqualTo(Rendering.Ended)
        repeat(2) { assertThat(openOutcome()).isInstanceOf(Outcome.Done::class.java) }
    }

    /** Deux sessions sont ouvertes : une troisième est refusée, une fois l'attente d'une place écoulée (B3). */
    @Test
    fun aThirdSessionIsRefusedOnceTheWaitIsOver() {
        repeat(2) { open() }
        val started = SystemClock.elapsedRealtime()

        val third = openOutcome()

        assertThat(third).isEqualTo(Outcome.Refused(listOf(Refusal.TooManySessions)))
        assertThat(SystemClock.elapsedRealtime() - started).isAtLeast(ProbeService.PLACE_WAIT_MILLIS)
    }

    /**
     * Une session fermée pendant un rendu lent ne ferme rien avant la fin du rendu, qui arrive entier ; puis elle rend
     * sa place, que prend l'ouverture qui suivait sa fermeture, au lieu d'être refusée (B3, B8).
     */
    @Test
    fun aSessionClosedDuringASlowRenderWaitsForItThenGivesItsPlace() {
        val first = open()
        open()
        val slow = scope.async { first.render(0, SLOW) }
        Thread.sleep(IN_FLIGHT_MILLIS)

        first.close()
        val third = openOutcome()

        assertThat(third).isInstanceOf(Outcome.Done::class.java)
        val rendered = runBlocking { withTimeout(TIMEOUT_MILLIS) { slow.await() } } as Rendering.Rendered
        assertThat(rendered.image.sameAs(reference(document, 0, SLOW))).isTrue()
        assertThat(ended(first)).isEqualTo(SessionState.Ended(null))
    }

    /**
     * La fermeture est une barrière (B8) : un rendu déjà reçu, qui attend son tour derrière celui d'une autre session
     * quand la sienne se ferme, finit sans image ; l'autre finit le sien.
     */
    @Test
    fun aRenderWaitingItsTurnWhenItsSessionClosesEndsWithoutAnImage() {
        val other = open()
        val closing = open()
        val slow = scope.async { other.render(0, SLOW) }
        Thread.sleep(IN_FLIGHT_MILLIS)
        val waiting = scope.async { closing.render(0, FRAME) }
        Thread.sleep(IN_FLIGHT_MILLIS)

        closing.close()

        assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { waiting.await() } }).isEqualTo(Rendering.Ended)
        assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { slow.await() } })
            .isInstanceOf(Rendering.Rendered::class.java)
        assertThat(ended(closing)).isEqualTo(SessionState.Ended(null))
    }

    /**
     * Un seul rendu en vol par session (B7) : un second, pendant le premier, est refusé sans attendre, et le premier
     * finit entier. Le client des sessions les fait l'un après l'autre : le binder seul peut en lancer deux.
     */
    @Test
    fun aSecondRenderInFlightIsRefused() = rawSession { remote ->
        val slow = scope.async(Dispatchers.IO) { remote.render(0, SLOW).result }
        Thread.sleep(IN_FLIGHT_MILLIS)

        assertThat(remote.render(0, FRAME).result).isEqualTo(RenderResult.Busy)
        assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { slow.await() } })
            .isInstanceOf(RenderResult.Rendered::class.java)
        assertThat(remote.render(0, FRAME).result).isInstanceOf(RenderResult.Rendered::class.java)
    }

    /** La mort du client ferme sa session (B8) : `:probe` la libère sans s'arrêter, et sa place se rend. */
    @Test
    fun theDeathOfTheClientReleasesItsSession() {
        open()
        val orphan = Intent(context, OrphanService::class.java)
            .putExtra(OrphanService.WORKSPACE, newWorkspace().name)
            .putExtra(OrphanService.INPUT, document.absolutePath)

        orphanBy(orphan) { probePid ->
            assertThat(openOutcome()).isInstanceOf(Outcome.Done::class.java)
            Thread.sleep(ProbeService.GRACE_MILLIS + MARGIN_MILLIS)
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        }
    }

    /**
     * Une ouverture abandonnée au moment où sa session s'ouvre ferme la session (B2) : sa place se rend, et `:probe` ne
     * s'arrête pas. Le fil de la coroutine est tenu pendant que la session s'ouvre ; elle n'y reprend qu'annulée.
     */
    @Test
    fun anOpeningAbandonedAsItsSessionOpensClosesIt() {
        val executor = Executors.newSingleThreadExecutor()
        val held = CountDownLatch(1)
        val holding = InputOpener { input, cancellation ->
            executor.execute { held.await() }
            readsDocument.open(input, cancellation)
        }
        try {
            val opening = scope.launch(executor.asCoroutineDispatcher()) {
                sessions.open(InputRef(0), null, newWorkspace(), holding)
            }
            Thread.sleep(OPENED_MILLIS)
            val probePid = checkNotNull(pidOf(PROBE))

            opening.cancel()
            held.countDown()
            runBlocking { opening.join() }

            repeat(2) { assertThat(openOutcome()).isInstanceOf(Outcome.Done::class.java) }
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        } finally {
            held.countDown()
            executor.shutdown()
        }
    }

    /**
     * Une ouverture annulée pendant qu'elle attend une place finit aussitôt (B3) : le chien de garde n'arrête pas
     * `:probe`, et les sessions ouvertes servent toujours.
     */
    @Test
    fun anOpeningCancelledWhileWaitingForAPlaceEndsAtOnce() {
        val first = open()
        open()
        val probePid = checkNotNull(pidOf(PROBE))
        val waiting = scope.launch { sessions.open(InputRef(0), null, newWorkspace(), readsDocument) }
        Thread.sleep(IN_FLIGHT_MILLIS)

        runBlocking { waiting.cancelAndJoin() }
        Thread.sleep(GRACE_MILLIS + MARGIN_MILLIS)

        assertThat(pidOf(PROBE)).isEqualTo(probePid)
        assertThat(render(first, 0, FRAME)).isInstanceOf(Rendering.Rendered::class.java)
    }

    /** Une ouverture qui ne rend pas la main après son annulation fait arrêter `:probe` (chien de garde, R-10). */
    @Test
    fun anOpeningStuckAfterItsCancelStopsTheEngine() {
        val (asked, stuck) = counting { _, _ ->
            Thread.sleep(STUCK_MILLIS)
            InputOpening.Unavailable(InputProblem.OPEN_FAILED)
        }
        val opening = scope.launch { sessions.open(InputRef(0), null, newWorkspace(), stuck) }
        assertThat(waitUntil(TIMEOUT_MILLIS) { asked.get() > 0 }).isTrue()
        val probePid = checkNotNull(pidOf(PROBE))

        runBlocking { opening.cancelAndJoin() }

        assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
    }

    /** `:probe` arrêté finit ses sessions (B1) : elles ne rendent plus rien. */
    @Test
    fun aStoppedEngineEndsItsSessions() {
        val session = open()

        Process.killProcess(checkNotNull(pidOf(PROBE)))

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(render(session, 0, FRAME)).isEqualTo(Rendering.Ended)
    }

    /** L'ouverture de [file] dans un espace neuf ; une session ouverte sera fermée à la fin du test. */
    private fun openOutcome(file: File = document): Outcome<Session> = runBlocking {
        withTimeout(TIMEOUT_MILLIS) { sessions.open(InputRef(0), null, newWorkspace(), opener(file)) }
    }.also { if (it is Outcome.Done) opened += it.value }

    private fun open(file: File = document): Session = (openOutcome(file) as Outcome.Done).value

    private fun render(session: Session, page: Int, frame: PageFrame): Rendering =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.render(page, frame) } }

    /** La fin de [session], qui doit venir. */
    private fun ended(session: Session): SessionState =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.state.first { it is SessionState.Ended } } }

    /**
     * Une session de [document] ouverte par le binder du service, sans le client des sessions : [use] reçoit son
     * binder. Puis elle est fermée deux fois, la seconde sans effet, et sa libération attendue.
     */
    private fun rawSession(use: (ISession) -> Unit) {
        val link = EngineConnection(context, service)
        val listener = SessionListener(link)
        val source = InputSource(listOf(InputRef(0)), readsDocument)
        try {
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            engine.openSession(SessionRequest(RAW_SESSION_ID, InputRef(0), null, newWorkspace()), source, listener)
            val opening = runBlocking { withTimeout(TIMEOUT_MILLIS) { listener.opening.await() } }
            val remote = (opening as SessionOpening.Opened).remote
            try {
                use(remote)
            } finally {
                remote.close()
                remote.close()
                runBlocking { withTimeout(TIMEOUT_MILLIS) { listener.released.await() } }
            }
        } finally {
            source.close()
            link.close()
        }
    }

    /** Les tailles des pages de [file], lues par PdfRenderer dans ce processus. */
    private fun pageSizesOf(file: File): List<PageSize> = rendererOf(file).use { renderer ->
        List(renderer.pageCount) { page -> renderer.openPage(page).use { PageSize(it.width.toFloat(), it.height.toFloat()) } }
    }

    /**
     * Ce que PdfRenderer dessine de [page] de [file] dans ce processus, comme la visionneuse le demande : fond blanc,
     * cadre de [PageFit]. Écrit ici à part, sans le code du moteur : c'est l'oracle de son rendu.
     */
    private fun reference(file: File, page: Int, frame: PageFrame): Bitmap = rendererOf(file).use { renderer ->
        renderer.openPage(page).use { opened ->
            val plan = checkNotNull(PageFit.render(PageSize(opened.width.toFloat(), opened.height.toFloat()), frame))
            Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
                opened.render(this, null, transformOf(plan), PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    private fun transformOf(plan: PageRender) = Matrix().apply {
        setScale(plan.scale, plan.scale)
        postTranslate(plan.dx, plan.dy)
    }

    private fun rendererOf(file: File) = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))

    /** Un pixel sombre au moins : l'image n'est pas une page blanche, qu'un décalage faux rendrait aussi. */
    private fun Bitmap.hasInk(): Boolean = (0 until height).any { y ->
        (0 until width).any { x -> Color.red(getPixel(x, y)) < INK_LEVEL }
    }

    private companion object {
        const val COLUMN = 300
        val FRAME = PageFrame(COLUMN, maxPixels = COLUMN * COLUMN * PageFit.MAX_ASPECT.toLong())

        /**
         * Le milieu du haut d'une page A4 posée dans une colonne de 1 000 pixels : le texte du document y est (lignes 130
         * à 263, colonnes 107 à 856 ; relu par PDFium), et le haut de la page, sans décalage, serait une autre image.
         */
        const val REGION_LEFT = 250
        const val REGION_TOP = 100
        const val REGION_WIDTH = 500
        const val REGION_HEIGHT = 400
        val REGION = PageFrame(
            1_000,
            PixelRect(REGION_LEFT, REGION_TOP, REGION_LEFT + REGION_WIDTH, REGION_TOP + REGION_HEIGHT),
            maxPixels = 1_000_000,
        )

        /** Le cadre que [ProbeRaster] rend lentement. */
        val SLOW = PageFrame(ProbeRaster.SLOW_WIDTH, maxPixels = ProbeRaster.SLOW_WIDTH * 1_000L)

        /** Le rendu lent a passé le verrou et dort : un quart de son sommeil. */
        const val IN_FLIGHT_MILLIS = ProbeRaster.SLOW_MILLIS / 4

        /** De quoi ouvrir un petit document, bien moins d'une seconde sur les trois appareils. */
        const val OPENED_MILLIS = 3_000L
        const val STUCK_MILLIS = 10_000L
        const val INK_LEVEL = 128

        /** L'identifiant de la session ouverte par le binder seul ; [EngineProcess] tire les siens au hasard. */
        const val RAW_SESSION_ID = 1L
    }
}
