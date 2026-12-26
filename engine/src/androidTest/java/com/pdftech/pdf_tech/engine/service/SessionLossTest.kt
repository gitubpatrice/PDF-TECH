package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Service
import android.content.ComponentName
import android.os.Process
import android.os.SystemClock
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.Passage
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionCalls
import com.pdftech.pdf_tech.engine.client.StopCause
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.onEmulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Les morts de `:probe` pendant que des sessions sont ouvertes, et ce que chacune en perd (D-062, B.3). Une mort que
 * personne n'a demandée, ou l'échéance d'un rendu (B7), pendant que PdfRenderer rendait une page, est imputée à la
 * session de cette page, que sa marque nomme (A3) : `PageStopped`. Toute autre mort ne coûte rien à une session :
 * `EngineStopped`. Une ouverture pendant laquelle PdfRenderer tue ou bloque `:probe` est celle d'un document illisible.
 */
internal class SessionLossTest : SessionHarness() {
    /** Un document de plusieurs pages : la marque d'une page autre que la première ne se confond pas avec l'ouverture. */
    private val pages = Corpus.file(SAME_TERMS)

    /**
     * Chaque passage dans PdfRenderer est sous sa marque jusqu'à son retour (A3) : l'ouverture, puis un rendu, que la
     * page se rende ou lève. Lue comme le client la lit à une mort que personne n'a demandée.
     */
    @Test
    fun eachPassInPdfRendererIsMarkedUntilItReturns() {
        val workspace = newWorkspace()
        val session = open(pages, workspace)
        val mark = markIn(workspace)
        assertThat(mark.blamedFor(null)).isNull()

        val slow = scope.async { session.render(PAGE, SLOW) }
        assertMarked(mark, Passage(PAGE))
        assertThat(awaited(slow)).isInstanceOf(Rendering.Rendered::class.java)
        assertThat(mark.blamedFor(null)).isNull()

        assertThat(render(session, PAGE, FAILING)).isEqualTo(Rendering.PageUnrenderable)
        assertThat(mark.blamedFor(null)).isNull()
    }

    /**
     * `:probe` mort pendant que PdfRenderer rendait une page (son natif qui plante) : la mort est imputée à la session
     * qui la rendait, avec cette page, et pas à l'autre session ouverte. Une session neuve rend dans un `:probe` neuf.
     */
    @Test
    fun aDeathWhileRenderingAPageIsImputedToItsSessionAlone() {
        val dying = open(pages)
        val other = open()
        val probePid = checkNotNull(pidOf(PROBE))

        assertThat(render(dying, PAGE, DYING)).isEqualTo(Rendering.Ended)

        assertThat(ended(dying)).isEqualTo(SessionState.Ended(SessionLoss.PageStopped(PAGE)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertRendersAsPdfRenderer(open())
        assertThat(pidOf(PROBE)).isNotEqualTo(probePid)
    }

    /**
     * La marque d'un rendu garde la place que celle de l'ouverture a prise (C.1, point 5) : le disque rempli après
     * l'ouverture, la page qui tue PdfRenderer est encore imputée à sa session. Sur un émulateur seulement.
     */
    @Test
    fun aDiskFilledAfterTheOpeningStillBlamesThePage() {
        assumeTrue("disque rempli sur un émulateur seulement", onEmulator())
        val dying = open(pages)

        Ballast(context).use { ballast ->
            ballast.fill()
            assertThat(render(dying, PAGE, DYING)).isEqualTo(Rendering.Ended)
        }

        assertThat(ended(dying)).isEqualTo(SessionState.Ended(SessionLoss.PageStopped(PAGE)))
    }

    /**
     * L'original réécrit entre deux rendus (C.1, point 4) : le rendu suivant n'entre pas dans PdfRenderer, où son cadre
     * arrêterait `:probe`, et la session finit d'elle-même, `OriginalChanged`. `:probe` vit, l'autre session rend encore,
     * et le fichier rouvert se montre dans sa nouvelle version.
     */
    @Test
    fun anOriginalRewrittenBetweenTwoRendersLosesItsSessionAlone() {
        val original = changeable()
        val session = open(original)
        val other = open()
        val probePid = checkNotNull(pidOf(PROBE))
        assertRendersAsPdfRenderer(session, file = original)

        original.writeBytes(pages.readBytes())
        assertThat(render(session, 0, DYING)).isEqualTo(Rendering.Ended)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OriginalChanged))
        assertRendersAsPdfRenderer(other)
        assertRendersAsPdfRenderer(open(original), PAGE, file = pages)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
    }

    /**
     * Un rendu qui épuise le tas (C.2), sous ses deux formes : il rend `Ended`, et le client arrête `:probe`, que la sonde
     * patiente ne quitterait jamais d'elle-même. Ni sa page ni sa session n'en sont accusées : toutes finissent
     * `EngineStopped`, et une suivante rend dans un `:probe` neuf.
     */
    @Test
    fun aRenderThatExhaustsTheHeapGetsTheEngineStoppedAndBlamesNoSession() {
        val patient = sessionsOf(probeProcess(PatientProbeService::class.java))
        for (exhausting in listOf(EXHAUSTING, EXHAUSTING_DISGUISED)) {
            val other = open(client = patient)
            val session = open(pages, client = patient)
            val probePid = checkNotNull(pidOf(PROBE))

            assertThat(render(session, PAGE, exhausting)).isEqualTo(Rendering.Ended)

            for (lost in listOf(session, other)) {
                assertThat(ended(lost)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
            }
            val next = open()
            assertRendersAsPdfRenderer(next)
            assertThat(pidOf(PROBE)).isNotEqualTo(probePid)
            next.close()
            ended(next)
        }
    }

    /**
     * Un processus que son rendu a épuisé ne rend plus rien (C.2), le temps qu'on l'arrête : le rendu coupable dit
     * l'épuisement, une fois ; celui d'une autre session, que son cadre ferait mourir `:probe`, n'entre pas dans
     * PdfRenderer. Par le binder seul, sur une sonde patiente : rien ne l'arrête.
     */
    @Test
    fun anExhaustedEngineRendersNothingMore() = onAPatientProbe { engine, _ ->
        InputSource(listOf(InputRef(0)), readsDocument).use { source ->
            val (guilty, other) = listOf(RAW_SESSION_ID, RAW_SESSION_ID + 1).map { id ->
                HeldListener().also { engine.openSession(rawRequest(id), source, it) }
            }.map { awaited(it.opened) }

            assertThat(guilty.render(0, EXHAUSTING).result).isEqualTo(RenderResult.Exhausted)

            assertThat(other.render(0, DYING).result).isEqualTo(RenderResult.Ended)
            assertThat(guilty.render(0, DYING).result).isEqualTo(RenderResult.Ended)
        }
    }

    /**
     * Un arrêt que le client demande pendant un rendu (ici, pour le chien de garde d'une tâche) n'est pas imputé à la
     * session, bien que la marque de sa page soit restée : l'arrêt a sa propre raison.
     */
    @Test
    fun aStopAskedDuringARenderIsNotImputedToTheSession() {
        val workspace = newWorkspace()
        val session = open(pages, workspace)
        val slow = scope.async { session.render(PAGE, SLOW) }
        assertMarked(markIn(workspace), Passage(PAGE))

        process.link().stop(StopCause.Watchdog)

        assertThat(awaited(slow)).isEqualTo(Rendering.Ended)
        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(markIn(workspace).blamedFor(null)).isEqualTo(Passage(PAGE))
    }

    /**
     * `:probe` qui s'arrête de lui-même (ici, orphelin d'une tâche qui ne rend pas la main, après sa grâce) attend la
     * fin du passage dans PdfRenderer en cours. Le client ne connaît pas la cause d'un tel arrêt : deux sessions qui
     * rendent sans cesse, et tiennent le verrou de rendu à tour de rôle, finissent sans que la mort leur soit imputée.
     */
    @Test
    fun anEngineThatStopsItselfLetsThePassInPdfRendererEnd() {
        val rendering = List(2) { open(pages) }
        rendering.forEach(::renderUntilItEnds)

        orphanOf(Probe.STUCK) {
            rendering.forEach { assertThat(ended(it)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped)) }
        }
    }

    /**
     * Une mort que personne n'a demandée, hors de PdfRenderer (ici, pendant qu'une ouverture attend sa place), n'est
     * imputée à personne : les sessions ouvertes finissent `EngineStopped`, et l'ouverture `Failed(EngineStopped)`, que
     * l'appli peut rejouer.
     */
    @Test
    fun aDeathOutsidePdfRendererIsImputedToNoOne() {
        val held = List(2) { open() }
        val waiting = scope.async { sessions.open(InputRef(0), null, newWorkspace(), analysis = false, readsDocument) }
        Thread.sleep(IN_FLIGHT_MILLIS)

        Process.killProcess(checkNotNull(pidOf(PROBE)))

        assertThat(awaited(waiting)).isEqualTo(Outcome.Failed(Failure.EngineStopped))
        held.forEach { assertThat(ended(it)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped)) }
    }

    /**
     * `:probe` mort pendant que PdfRenderer ouvrait un document : le document est illisible, et l'appli ne le rouvre pas
     * en boucle. La session ouverte d'un autre document, dans le même `:probe`, finit sans que la mort lui soit imputée.
     */
    @Test
    fun anOpeningThatKillsTheEngineIsUnreadable() {
        val other = open()
        val fatal = sessionsOf(probeProcess(FatalOpeningProbeService::class.java))

        assertThat(openOutcome(readsDocument, client = fatal)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
    }

    /**
     * Un arrêt que le client demande pendant que PdfRenderer ouvre un document (ici, pour le chien de garde d'une
     * tâche) ne le dit pas illisible, bien que la marque de l'ouverture soit restée : l'ouverture finit
     * `Failed(EngineStopped)`, que l'appli peut rejouer.
     */
    @Test
    fun aStopAskedDuringAnOpeningIsNotImputedToTheDocument() {
        val slowProcess = probeProcess(SlowOpeningProbeService::class.java)
        val workspace = newWorkspace()
        val opening = scope.async {
            sessionsOf(slowProcess).open(InputRef(0), null, workspace, analysis = false, readsDocument)
        }
        assertMarked(markIn(workspace), RenderMark.OPENING)

        slowProcess.acquire().use { slowProcess.link().stop(StopCause.Watchdog) }

        assertThat(awaited(opening)).isEqualTo(Outcome.Failed(Failure.EngineStopped))
        assertThat(markIn(workspace).blamedFor(null)).isEqualTo(RenderMark.OPENING)
    }

    /**
     * Un rendu qui ne rend pas la main (une page qui bloque PdfRenderer) : à son échéance, ni avant ni bien après, le
     * client arrête `:probe` (B7). La mort est imputée à la session de cette page, que sa marque nomme, et pas à l'autre
     * session ; une session neuve rend dans un `:probe` neuf.
     */
    @Test
    fun aRenderThatDoesNotReturnIsStoppedAtItsDeadline() {
        val stuck = open(pages, client = sessionsOf(process, DEADLINE_MILLIS))
        val other = open()
        val probePid = checkNotNull(pidOf(PROBE))

        assertEndsAtTheDeadline { assertThat(render(stuck, PAGE, STUCK)).isEqualTo(Rendering.Ended) }

        assertThat(ended(stuck)).isEqualTo(SessionState.Ended(SessionLoss.PageStopped(PAGE)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertRendersAsPdfRenderer(open())
        assertThat(pidOf(PROBE)).isNotEqualTo(probePid)
    }

    /** Un rendu qui rend la main à temps lève son échéance : `:probe` vit, et la session rend encore, bien après. */
    @Test
    fun aRenderThatReturnsInTimeLeavesTheEngine() {
        val session = open(client = sessionsOf(process, DEADLINE_MILLIS))
        val probePid = checkNotNull(pidOf(PROBE))

        assertRendersAsPdfRenderer(session)
        Thread.sleep(DEADLINE_MILLIS + MARGIN_MILLIS)

        assertThat(session.state.value).isNotInstanceOf(SessionState.Ended::class.java)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
        assertRendersAsPdfRenderer(session)
    }

    /**
     * L'échéance d'un rendu survit à son appelant annulé (la page quittée) : l'appel ne s'interrompt pas, et sans elle
     * un rendu bloqué figerait `:probe`. La session finit sur sa page.
     */
    @Test
    fun aDeadlineOutlivesItsCancelledCaller() {
        val workspace = newWorkspace()
        val session = open(pages, workspace, sessionsOf(process, DEADLINE_MILLIS))

        assertEndsAtTheDeadline {
            val caller = scope.launch { session.render(PAGE, STUCK) }
            assertMarked(markIn(workspace), Passage(PAGE))
            caller.cancel()
            assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.PageStopped(PAGE)))
        }
    }

    /**
     * Un appel qui lève (ici, une erreur du client) lève aussi son échéance : `:probe` n'est pas arrêté pour un appel
     * fini, quelle qu'en soit l'issue.
     */
    @Test
    fun aCallThatThrowsLiftsItsDeadline() {
        process.acquire().use {
            val link = process.link()
            checkNotNull(runBlocking { link.ready() })
            val probePid = checkNotNull(pidOf(PROBE))
            val calls = SessionCalls(Dispatchers.IO, scope, DEADLINE_MILLIS, GRACE_MILLIS)

            assertThrows(IllegalStateException::class.java) {
                runBlocking { calls.call<Unit>(link, {}) { error("appel qui lève") } }
            }
            Thread.sleep(DEADLINE_MILLIS + MARGIN_MILLIS)

            assertThat(link.stopped).isFalse()
            assertThat(pidOf(PROBE)).isEqualTo(probePid)
        }
    }

    /**
     * L'échéance d'un rendu qui attend le verrou, derrière le passage bloqué d'une autre session, impute la mort à ce
     * passage, que sa marque nomme (D-062, révision de B.3) : la session dont l'échéance expire la première n'est pas
     * celle qui bloque.
     */
    @Test
    fun aDeadlineWhileWaitingForTheLockBlamesThePassInPdfRenderer() {
        val workspace = newWorkspace()
        val stuck = open(pages, workspace, sessionsOf(process, PATIENT_MILLIS))
        val waiting = open(client = sessionsOf(process, DEADLINE_MILLIS))
        scope.launch { stuck.render(PAGE, STUCK) }
        assertMarked(markIn(workspace), Passage(PAGE))

        assertEndsAtTheDeadline { assertThat(render(waiting, 0, FRAME)).isEqualTo(Rendering.Ended) }

        assertThat(ended(stuck)).isEqualTo(SessionState.Ended(SessionLoss.PageStopped(PAGE)))
        assertThat(ended(waiting)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
    }

    /**
     * L'échéance d'un rendu qui attend le verrou, derrière une ouverture bloquée dans PdfRenderer, impute la mort à
     * l'ouverture, que sa marque nomme : le document est illisible, et l'appli ne le rouvre pas en boucle. La session
     * dont l'échéance expire finit sans que la mort lui soit imputée.
     */
    @Test
    fun aDeadlineWhileAnOpeningIsStuckMakesTheDocumentUnreadable() {
        val stuckProcess = probeProcess(StuckOpeningProbeService::class.java)
        val waiting = open(Corpus.file(ONE_PAGE), client = sessionsOf(stuckProcess, DEADLINE_MILLIS))
        val workspace = newWorkspace()
        val opening = scope.async {
            sessionsOf(stuckProcess).open(InputRef(0), null, workspace, analysis = false, opener(pages))
        }
        assertMarked(markIn(workspace), RenderMark.OPENING)

        assertEndsAtTheDeadline { assertThat(render(waiting, 0, FRAME)).isEqualTo(Rendering.Ended) }

        assertThat(awaited(opening)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
        assertThat(ended(waiting)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
    }

    /**
     * Une session est un usager de `:probe` (D-062, A ; B.3) : une tâche lancée puis finie par le même client du
     * processus, qui se retire en partant, ne délie pas `:probe`. Il reste lié, hors du cache où le système l'arrête
     * quand il veut, et la session y rend toujours.
     */
    @Test
    fun aJobThatComesAndGoesLeavesTheSessionItsEngine() {
        val session = open()
        val probePid = checkNotNull(pidOf(PROBE))

        engineJobs(GRACE_MILLIS, process).use { jobs ->
            assertThat(outcome(Probe.DONE, on = jobs)).isInstanceOf(Outcome.Done::class.java)
        }
        Thread.sleep(MARGIN_MILLIS)

        val probe = checkNotNull(processOf(PROBE))
        assertThat(probe.pid).isEqualTo(probePid)
        assertThat(probe.importance).isLessThan(RunningAppProcessInfo.IMPORTANCE_CACHED)
        assertRendersAsPdfRenderer(session)
    }

    /**
     * [block] dure au moins l'échéance courte des tests, et finit avant celle d'une session patiente : c'est l'échéance
     * courte qui a arrêté `:probe`, ni plus tôt, ni une autre.
     */
    private fun assertEndsAtTheDeadline(block: () -> Unit) {
        val start = SystemClock.elapsedRealtime()
        block()
        val elapsed = SystemClock.elapsedRealtime() - start
        assertThat(elapsed).isAtLeast(DEADLINE_MILLIS)
        assertThat(elapsed).isLessThan(PATIENT_MILLIS)
    }

    /** La marque des passages de la session de [workspace], que le client lit. */
    private fun markIn(workspace: WorkspaceRef) = RenderMark(directoryOf(workspace))

    /** [mark] nomme [passage] avant le délai : il a commencé, et dure. */
    private fun assertMarked(mark: RenderMark, passage: Passage) {
        assertThat(waitUntil(TIMEOUT_MILLIS) { mark.blamedFor(null) == passage }).isTrue()
    }

    /** [session] rend sa page lentement, encore et encore, jusqu'à sa fin. */
    private fun renderUntilItEnds(session: Session) {
        scope.launch {
            while (true) {
                when (val rendering = session.render(PAGE, SLOW)) {
                    is Rendering.Rendered -> rendering.image.recycle()
                    Rendering.PageUnrenderable -> Unit
                    Rendering.Ended -> break
                }
            }
        }
    }

    /** Un processus client du service [serviceClass] de `:probe`, à lui. */
    private fun probeProcess(serviceClass: Class<out Service>) = EngineProcess(context, ComponentName(context, serviceClass))

    private companion object {
        /** La page que les tests rendent, la deuxième du document. */
        const val PAGE = 1

        /** Le cadre que [ProbeRaster] rend en arrêtant `:probe`. */
        val DYING = PageFrame(ProbeRaster.DYING_WIDTH, maxPixels = ProbeRaster.DYING_WIDTH * 1_000L)

        /** Le cadre que [ProbeRaster] rend en levant. */
        val FAILING = PageFrame(ProbeRaster.FAILING_WIDTH, maxPixels = ProbeRaster.FAILING_WIDTH * 1_000L)

        /** Les cadres que [ProbeRaster] rend en épuisant le tas, sous ses deux formes. */
        val EXHAUSTING = PageFrame(ProbeRaster.EXHAUSTING_WIDTH, maxPixels = ProbeRaster.EXHAUSTING_WIDTH * 1_000L)
        val EXHAUSTING_DISGUISED =
            PageFrame(ProbeRaster.EXHAUSTING_DISGUISED_WIDTH, maxPixels = ProbeRaster.EXHAUSTING_DISGUISED_WIDTH * 1_000L)

        /** Le cadre que [ProbeRaster] rend sans rendre la main. */
        val STUCK = PageFrame(ProbeRaster.STUCK_WIDTH, maxPixels = ProbeRaster.STUCK_WIDTH * 1_000L)

        /** L'échéance courte des tests : un rendu ordinaire de la sonde rend la main bien avant. */
        const val DEADLINE_MILLIS = 2_000L

        /** Une échéance qui n'expire pas pendant le test, quand celle d'une autre session expire. */
        const val PATIENT_MILLIS = 3 * DEADLINE_MILLIS

        /** Un document d'une page, que [StuckOpener] ouvre sans bloquer. */
        const val ONE_PAGE = "limites/droits-usage-ur.pdf"
    }
}
