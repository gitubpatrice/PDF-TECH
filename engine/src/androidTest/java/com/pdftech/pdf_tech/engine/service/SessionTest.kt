package com.pdftech.pdf_tech.engine.service

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.ClientSession
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.EngineSessions
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.RenderReply
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.SessionOpening
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.StopCause
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.LimitKind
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
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Les sessions de la visionneuse d'un processus à l'autre (D-062, B.1 et B.2) : le processus du test tient la place de
 * l'appli, `:probe` celle de `:pdf`, avec le vrai binder du service et le vrai PdfRenderer, que [ProbeRaster] ralentit
 * à la demande. Les places des sessions valent pour `:probe` entier : ce qu'un test ouvre, [closeAll] le ferme et en
 * attend la fin, pour que le suivant les trouve libres.
 */
internal class SessionTest : FrontierHarness() {
    private val process = EngineProcess(context, service)
    private val sessions = EngineSessions(process, Dispatchers.IO, scope, GRACE_MILLIS)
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
        val rendered = awaited(slow) as Rendering.Rendered
        assertThat(rendered.image.sameAs(reference(document, 0, SLOW))).isTrue()
        assertThat(ended(first)).isEqualTo(SessionState.Ended(null))
    }

    /**
     * La fermeture est une barrière (B8) : un rendu déjà reçu, qui attend son tour derrière celui d'une autre session
     * quand la sienne se ferme, finit sans image ; l'autre finit le sien. Rendu et fermeture passent par le binder : la
     * réponse vient de `:probe`, jamais de l'état que le client des sessions tient de son côté.
     */
    @Test
    fun aRenderWaitingItsTurnWhenItsSessionClosesEndsWithoutAnImage() {
        val other = open()
        rawSession { closing ->
            val slow = scope.async { other.render(0, SLOW) }
            Thread.sleep(IN_FLIGHT_MILLIS)
            val waiting = scope.async(Dispatchers.IO) { closing.render(0, FRAME).result }
            Thread.sleep(IN_FLIGHT_MILLIS)

            closing.close()

            assertThat(awaited(waiting)).isEqualTo(RenderResult.Ended)
            assertThat(awaited(slow)).isInstanceOf(Rendering.Rendered::class.java)
        }
    }

    /**
     * Fermée deux fois par son binder pendant un rendu, que sa libération attend, une session se libère une fois (B2,
     * B8) : le rendu finit entier, et [rawSession] voit un seul accusé, `:probe` vivant.
     */
    @Test
    fun closingTwiceDuringARenderReleasesTheSessionOnce() = rawSession { remote ->
        val slow = scope.async(Dispatchers.IO) { remote.render(0, SLOW).result }
        Thread.sleep(IN_FLIGHT_MILLIS)

        remote.close()
        remote.close()

        assertThat(awaited(slow)).isInstanceOf(RenderResult.Rendered::class.java)
    }

    /**
     * Libérée, une session est lâchée par son binder (B2), que l'appli tient autant qu'elle veut : sinon, la session
     * tenant l'écouteur de l'appli, chaque session libérée resterait dans les deux processus, un cycle qu'aucun des deux
     * ramasse-miettes ne voit. Dans ce processus, hors du service, où le ramasse-miettes se commande.
     */
    @Test
    fun aReleasedSessionIsLetGoByItsBinder() {
        val listener = HeldListener()

        val session = releasedInThisProcess(listener)

        assertThat(waitUntil(TIMEOUT_MILLIS) { collected(session) }).isTrue()
        // Le binder, gardé jusqu'ici (sans quoi le ramasse-miettes l'emporterait avec la session), ne la sert plus.
        assertThat(awaited(listener.opened).render(0, FRAME).result).isEqualTo(RenderResult.Ended)
    }

    /**
     * Une réponse vide de `:pdf` (l'image qui n'a pas pu s'écrire dans la réponse, dont l'exception ne traverse pas)
     * dit la page impossible à rendre, sans lever chez l'appli.
     */
    @Test
    fun anEmptyReplyIsAnUnrenderablePage() {
        val empty = object : ISession.Stub() {
            override fun render(page: Int, frame: PageFrame): RenderReply? = null

            override fun close() = Unit
        }
        val link = EngineConnection(context, service)
        try {
            val session = ClientSession(
                SessionOpening.Opened(empty, 1, PageSize(1f, 1f)),
                link,
                SessionListener(link),
                Dispatchers.IO,
                use = {},
            )

            assertThat(render(session, 0, FRAME)).isEqualTo(Rendering.PageUnrenderable)
        } finally {
            link.close()
        }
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

    /**
     * Un fichier qui n'est pas un PDF est illisible (B6). Les sessions ouvertes rendent toujours ; sous Android 8, où
     * le refus perd PdfRenderer pour `:probe`, le client l'arrête, et une session neuve rend dans un `:probe` neuf.
     */
    @Test
    fun aFileThatIsNotAPdfIsUnreadableAndTheOpenSessionsRenderOn() =
        refusedThenRenderingOn(Corpus.file(NOT_A_PDF), Refusal.Unreadable)

    /** Un fichier chiffré d'un mot de passe le demande (B6) ; les sessions ouvertes, comme après un fichier illisible. */
    @Test
    fun anEncryptedFileAsksForItsPasswordAndTheOpenSessionsRenderOn() =
        refusedThenRenderingOn(Corpus.file(ENCRYPTED), Refusal.PasswordRequired)

    /**
     * Sous Android 8, un `:probe` dont un refus a perdu PdfRenderer s'arrête de lui-même après sa grâce, si le client ne
     * l'arrête pas (B6). Par le binder du service, sans le client des sessions, qui l'arrêterait.
     */
    @Test
    fun aSpoiledEngineStopsItselfIfTheClientDoesNot() {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1)
        spoilable(service) { engine, source, probePid ->
            val refused = HeldListener()

            engine.openSession(SessionRequest(RAW_SESSION_ID, NOT_A_PDF_INPUT, null, newWorkspace()), source, refused)

            val result = awaited(refused.notOpened)
            assertThat(result.end).isEqualTo(JobEnd.Refused(listOf(Refusal.Unreadable)))
            assertThat(result.spoilsRenderer).isTrue()
            assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
        }
    }

    /**
     * Sous Android 8, dans un `:probe` dont un refus a perdu PdfRenderer (B6) : une session ouverte n'y rend plus rien et
     * s'y ferme sans le faire tomber (PdfRenderer lèverait en se fermant), et rien ne s'y ouvre plus. Par le binder
     * d'une sonde patiente, que seul le test arrête.
     */
    @Test
    fun aSpoiledEngineServesNothingMoreAndClosesWithoutFalling() {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1)
        spoilable(ComponentName(context, PatientProbeService::class.java)) { engine, source, probePid ->
            val open = HeldListener()
            val refused = HeldListener()
            val late = HeldListener()
            engine.openSession(SessionRequest(RAW_SESSION_ID, InputRef(0), null, newWorkspace()), source, open)
            val remote = awaited(open.opened)
            engine.openSession(SessionRequest(RAW_SESSION_ID + 1, NOT_A_PDF_INPUT, null, newWorkspace()), source, refused)
            assertThat(awaited(refused.notOpened).spoilsRenderer).isTrue()

            assertThat(remote.render(0, FRAME).result).isEqualTo(RenderResult.Ended)
            engine.openSession(SessionRequest(RAW_SESSION_ID + 2, InputRef(0), null, newWorkspace()), source, late)
            assertThat(awaited(late.notOpened).end).isEqualTo(JobEnd.Failed(Failure.EngineStopped))
            remote.close()
            awaited(open.released)

            Thread.sleep(MARGIN_MILLIS)
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        }
    }

    /**
     * Une page que le document compte sans l'avoir ne se rend pas, et la session continue (B6) : ses autres pages se
     * rendent.
     */
    @Test
    fun aPageTheDocumentCountsWithoutHavingItIsUnrenderable() {
        val session = open(countingAPageItLacks(pages = 1))

        assertThat(session.pages).isEqualTo(2)
        assertThat(render(session, 1, FRAME)).isEqualTo(Rendering.PageUnrenderable)
        assertThat(render(session, 0, FRAME)).isInstanceOf(Rendering.Rendered::class.java)
    }

    /**
     * Un document dont la première page manque est illisible (B6) : la session n'a pas de page à montrer. L'échec d'une
     * page ne perd pas PdfRenderer, même sous Android 8 : la session ouverte rend toujours, après le ramasse-miettes et
     * les finalisations de `:probe`, qui vit.
     */
    @Test
    fun aDocumentWhoseFirstPageIsMissingIsUnreadable() {
        val session = open()
        val probePid = checkNotNull(pidOf(PROBE))

        assertThat(openOutcome(countingAPageItLacks(pages = 0))).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))

        assertRendersItsFirstPage(session, COLLECTING)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
    }

    /**
     * Sous Android 8, une ouverture qui attendait sa place pendant qu'une autre se faisait refuser trouve PdfRenderer
     * perdu, et finit `Failed(EngineStopped)` sans l'appeler (B6) : la perte se lit sous le verrou de rendu. C commence
     * avant le refus de B (un contrôle à son entrée ne le verrait pas) ; sa place est celle de A, que la libération de A
     * rend après le refus de B, derrière lui dans la file équitable du verrou, que tient un rendu lent de A.
     */
    @Test
    fun anOpeningQueuedBehindARefusalFindsTheRendererLost() {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1)
        spoilable(ComponentName(context, PatientProbeService::class.java)) { engine, source, _ ->
            val a = HeldListener()
            val b = HeldListener()
            val c = HeldListener()
            engine.openSession(SessionRequest(RAW_SESSION_ID, InputRef(0), null, newWorkspace()), source, a)
            val remote = awaited(a.opened)
            val slow = scope.async(Dispatchers.IO) { remote.render(0, SLOW).result }
            Thread.sleep(IN_FLIGHT_MILLIS)
            engine.openSession(SessionRequest(RAW_SESSION_ID + 1, NOT_A_PDF_INPUT, null, newWorkspace()), source, b)
            Thread.sleep(IN_FLIGHT_MILLIS)
            remote.close()
            engine.openSession(SessionRequest(RAW_SESSION_ID + 2, InputRef(0), null, newWorkspace()), source, c)
            assertThat(b.notOpened.isCompleted).isFalse()

            assertThat(awaited(b.notOpened).spoilsRenderer).isTrue()
            assertThat(awaited(c.notOpened).end).isEqualTo(JobEnd.Failed(Failure.EngineStopped))
            assertThat(runBlocking { withTimeout(TIMEOUT_MILLIS) { slow.await() } })
                .isInstanceOf(RenderResult.Rendered::class.java)
        }
    }

    /** Un tube se copie dans l'espace de la session, et son document se rend comme le fichier (B5.1). */
    @Test
    fun aPipeRendersAsItsFile() {
        val session = (openOutcome(pipeOf(document.readBytes())) as Outcome.Done).value

        assertThat(session.pages).isEqualTo(pageSizesOf(document).size)
        assertRendersItsFirstPage(session)
    }

    /** Un tube que son fournisseur ferme en erreur rend l'entrée indisponible (B5.1), comme pour une tâche. */
    @Test
    fun aPipeClosedWithAnErrorMakesTheInputUnavailable() {
        val failing = InputOpener { _, _ ->
            val (read, write) = ParcelFileDescriptor.createReliablePipe()
            feed(write, document.readBytes(), error = "fournisseur en panne")
            InputOpening.Opened(read)
        }

        assertThat(openOutcome(failing))
            .isEqualTo(Outcome.Failed(Failure.InputUnavailable(InputRef(0), InputProblem.READ_FAILED)))
    }

    /** Un tube plus long que le plafond des sessions est refusé (B5.1). */
    @Test
    fun aPipeLongerThanTheCeilingIsRefused() {
        val long = Corpus.file(LONG)
        assertThat(long.length()).isGreaterThan(ProbeService.SESSION_INPUT_BYTES)

        val refused = openOutcome(pipeOf(long.readBytes()))

        assertThat(refused)
            .isEqualTo(Outcome.Refused(listOf(Refusal.TooLarge(LimitKind.INPUT_BYTES, ProbeService.SESSION_INPUT_BYTES))))
    }

    /**
     * Une ouverture annulée pendant la copie d'un tube que son fournisseur ne finit pas finit aussitôt (B5.1) : la copie
     * lit l'annulation pendant qu'elle attend, le chien de garde n'arrête pas `:probe`, la copie inachevée s'efface, et
     * la place se rend.
     */
    @Test
    fun anOpeningCancelledWhileCopyingAPipeEndsAtOnce() {
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        try {
            Os.write(write.fileDescriptor, document.readBytes(), 0, PIPE_START_BYTES)
            val unfinished = InputOpener { _, _ -> InputOpening.Opened(read) }
            val workspace = newWorkspace()
            val opening = scope.launch { sessions.open(InputRef(0), null, workspace, unfinished) }
            Thread.sleep(OPENED_MILLIS)
            val probePid = checkNotNull(pidOf(PROBE))

            runBlocking { opening.cancelAndJoin() }
            Thread.sleep(GRACE_MILLIS + MARGIN_MILLIS)

            assertThat(pidOf(PROBE)).isEqualTo(probePid)
            assertThat(File(directoryOf(workspace), Workspace.INPUT).list().orEmpty()).isEmpty()
            repeat(2) { assertThat(openOutcome()).isInstanceOf(Outcome.Done::class.java) }
        } finally {
            write.close()
            read.close()
        }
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

    /**
     * [refused] refusé pour [refusal] pendant qu'une session est ouverte (B6). Sous Android 8, le refus a perdu
     * PdfRenderer pour `:probe` : le client l'arrête pour cette cause, la session finit avec lui, et une neuve rend sa
     * page dans un `:probe` neuf. Ensuite, le ramasse-miettes et les finalisations de `:probe` emportent le PdfRenderer
     * refusé, sans dommage : la session rend sa page comme PdfRenderer la dessine, et `:probe` vit.
     */
    private fun refusedThenRenderingOn(refused: File, refusal: Refusal) {
        val session = open()
        val probePid = checkNotNull(pidOf(PROBE))
        val use = process.acquire()
        try {
            val stopped = CompletableDeferred<StopCause?>()
            process.link().whenStopped { stopped.complete(it) }

            assertThat(openOutcome(refused)).isEqualTo(Outcome.Refused(listOf(refusal)))

            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1) {
                assertThat(awaited(stopped)).isEqualTo(StopCause.RendererSpoiled)
                assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
                assertRendersItsFirstPage(open())
            } else {
                assertRendersItsFirstPage(session, COLLECTING)
                assertThat(pidOf(PROBE)).isEqualTo(probePid)
            }
        } finally {
            use.close()
        }
    }

    /** [session] rend la première page de [document], cadrée par [frame], comme PdfRenderer la dessine. */
    private fun assertRendersItsFirstPage(session: Session, frame: PageFrame = FRAME) {
        val rendered = render(session, 0, frame) as Rendering.Rendered
        assertThat(rendered.image.sameAs(reference(document, 0, frame))).isTrue()
    }

    /**
     * [use] reçoit le binder du service [component] de `:probe`, par un lien à lui, une source dont l'entrée 0 est
     * [document] et l'entrée 1 [NOT_A_PDF], et le pid de `:probe`. Puis `:probe`, que [use] a pu laisser sans
     * PdfRenderer, est arrêté s'il vit encore, pour que le test suivant en trouve un neuf.
     */
    private fun spoilable(component: ComponentName, use: (IEngineService, InputSource, probePid: Int) -> Unit) {
        val files = listOf(document, Corpus.file(NOT_A_PDF))
        val link = EngineConnection(context, component)
        val source = InputSource(listOf(InputRef(0), NOT_A_PDF_INPUT)) { input, _ ->
            InputOpening.Opened(ParcelFileDescriptor.open(files[input.index], ParcelFileDescriptor.MODE_READ_ONLY))
        }
        try {
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            val probePid = checkNotNull(pidOf(PROBE))
            try {
                use(engine, source, probePid)
            } finally {
                if (pidOf(PROBE) == probePid) Process.killProcess(probePid)
                check(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != probePid }) { ":probe sans PdfRenderer toujours vivant" }
            }
        } finally {
            source.close()
            link.close()
        }
    }

    /**
     * Un PDF de [pages] pages qui en annonce une de plus (`/Count`), dont le dernier enfant de l'arbre des pages n'est
     * pas une page (un entier) : PDFium croit `/Count`, et ne trouve pas la dernière, sous Android 8 comme 14. Cet
     * enfant compte : sans lui, le PDFium d'Android 8 rend la première page une seconde fois (mesuré le 2026-12-17).
     */
    private fun countingAPageItLacks(pages: Int): File = File(directoryOf(newWorkspace()), "compte-menteur.pdf").also { file ->
        PDFBoxResourceLoader.init(context)
        PDDocument().use { pdf ->
            repeat(pages) { pdf.addPage(PDPage()) }
            pdf.pages.cosObject.getCOSArray(COSName.KIDS).add(COSInteger.get(NOT_A_PAGE))
            pdf.pages.cosObject.setInt(COSName.COUNT, pages + 1)
            pdf.save(file)
        }
    }

    /** L'ouverture de [file] dans un espace neuf ; une session ouverte sera fermée à la fin du test. */
    private fun openOutcome(file: File = document): Outcome<Session> = openOutcome(opener(file))

    /** L'ouverture de ce que donne [source] dans un espace neuf ; une session ouverte sera fermée à la fin du test. */
    private fun openOutcome(source: InputOpener): Outcome<Session> = runBlocking {
        withTimeout(TIMEOUT_MILLIS) { sessions.open(InputRef(0), null, newWorkspace(), source) }
    }.also { if (it is Outcome.Done) opened += it.value }

    private fun open(file: File = document): Session = (openOutcome(file) as Outcome.Done).value

    private fun render(session: Session, page: Int, frame: PageFrame): Rendering =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.render(page, frame) } }

    /** La fin de [session], qui doit venir. */
    private fun ended(session: Session): SessionState =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.state.first { it is SessionState.Ended } } }

    private fun <T> awaited(deferred: Deferred<T>): T = runBlocking { withTimeout(TIMEOUT_MILLIS) { deferred.await() } }

    /**
     * Une session de [document] ouverte par le binder du service, sans le client des sessions : [use] reçoit son
     * binder. Puis elle est fermée deux fois, la seconde sans effet : un seul accusé de sa libération, et `:probe` vit.
     */
    private fun rawSession(use: (ISession) -> Unit) {
        val link = EngineConnection(context, service)
        val listener = HeldListener()
        val source = InputSource(listOf(InputRef(0)), readsDocument)
        try {
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            val probePid = checkNotNull(pidOf(PROBE))
            engine.openSession(SessionRequest(RAW_SESSION_ID, InputRef(0), null, newWorkspace()), source, listener)
            val remote = awaited(listener.opened)
            try {
                use(remote)
            } finally {
                remote.close()
                remote.close()
                awaited(listener.released)
            }
            Thread.sleep(MARGIN_MILLIS)
            assertThat(listener.releases.get()).isEqualTo(1)
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        } finally {
            source.close()
            link.close()
        }
    }

    /**
     * Une session de [document] ouverte dans ce processus, hors du service, puis fermée par son binder, que [listener]
     * garde, comme l'appli ; sa libération attendue. Rend la session, sans la retenir.
     */
    private fun releasedInThisProcess(listener: HeldListener): WeakReference<ServedSession> {
        val session = ServedSession(
            SessionRequest(RAW_SESSION_ID, InputRef(0), null, newWorkspace()),
            InputSource(listOf(InputRef(0)), readsDocument),
            listener,
            SessionSupport(
                Workspaces(Workspaces.rootIn(context), DiskSpace.of(context)),
                SessionRules(PdfRendererOpener, Limits.ROTATE, placeWaitMillis = 0),
            ),
            forget = {},
            stopAfterGrace = {},
        )
        check(session.start()) { "session non démarrée" }
        awaited(listener.opened).close()
        awaited(listener.released)
        return WeakReference(session)
    }

    /** [session] ramassée, après un passage du ramasse-miettes de ce processus. */
    // ExplicitGarbageCollectionCall : ce que le test regarde est ce que le ramasse-miettes peut emporter.
    @Suppress("ExplicitGarbageCollectionCall")
    private fun collected(session: WeakReference<ServedSession>): Boolean {
        Runtime.getRuntime().gc()
        System.runFinalization()
        return session.get() == null
    }

    /** L'écouteur d'une session ouverte par son binder : il garde le binder de la session, et compte ses accusés. */
    private class HeldListener : ISessionListener.Stub() {
        val opened = CompletableDeferred<ISession>()
        val notOpened = CompletableDeferred<JobResult>()
        val released = CompletableDeferred<Unit>()
        val releases = AtomicInteger()

        override fun opened(session: ISession, pages: Int, firstPage: PageSize) {
            opened.complete(session)
        }

        override fun notOpened(result: JobResult) {
            notOpened.complete(result)
            opened.completeExceptionally(IllegalStateException("session non ouverte : ${result.end}"))
        }

        override fun released() {
            releases.incrementAndGet()
            released.complete(Unit)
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

        /** Le cadre que [ProbeRaster] rend après le ramasse-miettes et les finalisations de `:probe`. */
        val COLLECTING = PageFrame(ProbeRaster.COLLECTING_WIDTH, maxPixels = ProbeRaster.COLLECTING_WIDTH * 1_000L)

        /** Pas un PDF : du texte. */
        const val NOT_A_PDF = "pas-un-pdf.pdf"

        /** [NOT_A_PDF] dans la source de [spoilable]. */
        val NOT_A_PDF_INPUT = InputRef(1)

        /** L'enfant de l'arbre des pages qui n'est pas une page ([countingAPageItLacks]). */
        const val NOT_A_PAGE = 7L

        /** 250 pages, plus long que le plafond des sessions de la sonde. */
        const val LONG = "long-250p.pdf"

        /** Le début d'un document qu'un fournisseur écrit dans un tube, sans jamais le finir. */
        const val PIPE_START_BYTES = 1_024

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
