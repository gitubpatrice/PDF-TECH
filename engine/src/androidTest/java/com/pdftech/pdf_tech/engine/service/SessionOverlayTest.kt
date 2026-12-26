package com.pdftech.pdf_tech.engine.service

import android.content.ComponentName
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.KnownOverlay
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageOverlay
import com.pdftech.pdf_tech.engine.contract.PixelRect
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Les annotations d'une page à travers la frontière (D-062, D.4.3) : `:probe` prépare leur calque et le dessine, ce processus
 * reçoit l'image et ce qu'elle en montre. Ce que le calque dessine se prouve dans `OverlayBuilderTest`, sa préparation dans
 * [OverlayWorkTest], son cache dans [PageOverlaysTest].
 */
internal class SessionOverlayTest : SessionHarness() {
    private val file by lazy { AnnotatedPages.write(File(directoryOf(newWorkspace()), "annotee.pdf")) }

    @Before
    fun initPdfBox() {
        PdfBoxSetup.init(context)
    }

    /** Le calque prêt, la page se montre comme si elle peignait elle-même ses annotations, entière ou en tuile, tournée ou non. */
    @Test
    fun annotationsShowOnceTheirOverlayIsReady() {
        val twin = AnnotatedPages.twin(File(directoryOf(newWorkspace()), "jumelle.pdf"))
        val session = open(file, analysis = true)
        for ((page, tile) in mapOf(AnnotatedPages.SQUARE to TILE, AnnotatedPages.TURNED to TURNED_TILE)) {
            assertShows(session, page, FRAME, Annotations.NOT_SHOWN, file)

            assertThat(overlay(session, page)).isEqualTo(PageOverlay.Ready)

            for (frame in listOf(FRAME, tile)) assertShows(session, page, frame, Annotations.SHOWN, twin)
        }
    }

    @Test
    fun aPageWithNothingToDrawSaysSo() {
        val session = open(file, analysis = true)

        assertThat(overlay(session, AnnotatedPages.BARE)).isEqualTo(PageOverlay.Nothing)

        assertShows(session, AnnotatedPages.BARE, FRAME, Annotations.NONE, file)
    }

    @Test
    fun aPageOfTooManyAnnotationsShowsWithoutThem() {
        val session = open(file, analysis = true)

        repeat(2) { assertThat(overlay(session, AnnotatedPages.CROWDED)).isEqualTo(PageOverlay.NotDrawable) }

        assertShows(session, AnnotatedPages.CROWDED, FRAME, Annotations.NOT_SHOWN, file)
    }

    @Test
    fun aSessionThatOnlyRendersOrIsClosedPreparesNoOverlay() {
        val rendersOnly = open(file)
        val closed = open(file, analysis = true)
        closed.close()
        ended(closed)

        for (session in listOf(rendersOnly, closed)) assertThat(overlay(session, 0)).isEqualTo(PageOverlay.Unavailable)
    }

    /** Un calque sur lequel PdfRenderer lève : la page se montre sans lui, rien ne meurt, et il ne se redemande pas. */
    @Test
    fun anOverlayThatFailsLeavesThePageAndIsNotTriedAgain() {
        val session = open(file, analysis = true)
        val probePid = pidOf(PROBE)
        assertThat(overlay(session, 0)).isEqualTo(PageOverlay.Ready)

        assertShows(session, 0, FAILING, Annotations.NOT_SHOWN, file)

        assertThat(overlay(session, 0)).isEqualTo(PageOverlay.NotDrawable)
        assertShows(session, 0, FRAME, Annotations.NOT_SHOWN, file)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
    }

    /** `:probe` mort pendant le calque : la mort est imputée au calque, que l'appli ne redemandera pas, et non à la page. */
    @Test
    fun aDeathWhileDrawingAnOverlayIsImputedToIt() {
        val session = open(file, analysis = true)
        val other = open()
        assertThat(overlay(session, AnnotatedPages.TURNED)).isEqualTo(PageOverlay.Ready)

        assertThat(render(session, AnnotatedPages.TURNED, DYING)).isEqualTo(Rendering.Ended)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OverlayStopped(AnnotatedPages.TURNED)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertShows(open(file), AnnotatedPages.TURNED, FRAME, Annotations.NOT_SHOWN, file)
    }

    /** Le tas épuisé par un calque l'est comme par un rendu (C.2) : le client arrête `:probe`, et n'en accuse personne. */
    @Test
    fun anOverlayThatExhaustsTheHeapGetsTheEngineStopped() {
        val session = open(file, client = sessionsOf(probe(PatientProbeService::class.java)), analysis = true)
        assertThat(overlay(session, 0)).isEqualTo(PageOverlay.Ready)

        assertThat(render(session, 0, EXHAUSTING)).isEqualTo(Rendering.Ended)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
    }

    /** Sous Android 8, un calque refusé perd PdfRenderer (B6) : la session perd le sien, les autres le moteur, qui s'arrête. */
    @Test
    fun aRefusalThatSpoilsPdfRendererIsTheLossOfItsSession() {
        val client = sessionsOf(probe(RefusedOverlayProbeService::class.java))
        val session = open(file, client = client, analysis = true)
        val other = open(client = client)
        val probePid = checkNotNull(pidOf(PROBE))
        assertThat(overlay(session, 0)).isEqualTo(PageOverlay.Ready)

        assertThat(render(session, 0, FRAME)).isEqualTo(Rendering.Ended)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OverlayStopped(0)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
    }

    /** Si le client ne l'arrête pas, `:probe` s'arrête de lui-même après sa grâce. Par le binder seul. */
    @Test
    fun anEngineSpoiledByAnOverlayStopsItselfIfTheClientDoesNot() {
        val link = EngineConnection(context, ComponentName(context, RefusedOverlayProbeService::class.java))
        InputSource(listOf(InputRef(0)), opener(file)).use { source ->
            val listener = HeldListener()
            runBlocking {
                withTimeout(TIMEOUT_MILLIS) { link.submit { it.openSession(rawRequest(analysis = true), source, listener) } }
            }
            val remote = awaited(listener.opened)
            val probePid = checkNotNull(pidOf(PROBE))
            prepare(remote)

            assertThat(remote.render(0, FRAME).result).isEqualTo(RenderResult.OverlayRefused)

            assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
        }
        link.close()
    }

    /** Une session libérée ne tient plus aucun calque. */
    @Test
    fun aReleasedSessionHoldsNoOverlay() {
        val listener = HeldListener()
        val served = servedInThisProcess(listener, rawRequest(analysis = true), opener(file))
        prepare(awaited(listener.opened))
        assertThat(descriptorsOnCopies()).isEqualTo(1)

        served.close()
        awaited(listener.released)

        assertThat(descriptorsOnCopies()).isEqualTo(0)
    }

    /** Le calque de la première page, demandé par le binder [remote] de la session, prêt au retour. */
    private fun prepare(remote: ISession) {
        val task = HeldTask()
        remote.start(SessionTaskRequest(1, SessionDemand.Overlay(0)), task)
        assertThat(awaited(task.end)).isEqualTo(SessionTaskEnd.Overlaid(KnownOverlay.READY))
    }

    private fun overlay(session: Session, page: Int): PageOverlay =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.overlay(page) } }

    /** [session] rend [page] comme PdfRenderer dessine celle de [expected], et dit [annotations] de ses annotations. */
    private fun assertShows(session: Session, page: Int, frame: PageFrame, annotations: Annotations, expected: File) {
        val rendered = render(session, page, frame) as Rendering.Rendered
        assertWithMessage("page $page").that(rendered.annotations).isEqualTo(annotations)
        assertWithMessage("page $page").that(rendered.image.sameAs(reference(expected, page, frame))).isTrue()
    }

    private fun probe(serviceClass: Class<out ProbeService>) = EngineProcess(context, ComponentName(context, serviceClass))

    private companion object {
        const val ZOOMED = 4 * COLUMN

        /** Une tuile au coin du carré, sur la page droite, puis sur la page tournée. */
        val TILE = PageFrame(ZOOMED, PixelRect(150, 150, 350, 350), PageFit.MAX_PIXELS)
        val TURNED_TILE = PageFrame(ZOOMED, PixelRect(850, 100, 1000, 250), PageFit.MAX_PIXELS)

        /** Les cadres où [ProbeRaster] arrête `:probe`, lève ou épuise le tas en dessinant un calque. */
        val DYING = framed(ProbeRaster.OVERLAY_DYING_WIDTH)
        val FAILING = framed(ProbeRaster.OVERLAY_FAILING_WIDTH)
        val EXHAUSTING = framed(ProbeRaster.OVERLAY_EXHAUSTING_WIDTH)

        fun framed(width: Int) = PageFrame(width, maxPixels = width * 1_000L)
    }
}

/** La sonde dont PdfRenderer refuse tout calque, et s'y perd, comme sous Android 8. */
class RefusedOverlayProbeService : ProbeService() {
    override val raster: RasterOpener = TestOpener(copies = RasterOpening.Unreadable, losesOnRefusal = true)
}
