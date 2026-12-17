package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Service
import android.content.ComponentName
import android.os.Process
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.RenderMark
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
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.Test

/**
 * Les morts de `:probe` pendant que des sessions sont ouvertes, et ce que chacune en perd (D-062, B.3). Une mort que
 * personne n'a demandée, pendant que PdfRenderer rendait une page, est imputée à la session de cette page, que sa
 * marque nomme (A3) : `PageStopped`. Toute autre mort ne coûte rien à une session : `EngineStopped`. Une ouverture
 * pendant laquelle PdfRenderer tue `:probe` est celle d'un document illisible.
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
        assertMarked(mark, PAGE)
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
     * Un arrêt que le client demande pendant un rendu (ici, pour le chien de garde d'une tâche) n'est pas imputé à la
     * session, bien que la marque de sa page soit restée : l'arrêt a sa propre raison.
     */
    @Test
    fun aStopAskedDuringARenderIsNotImputedToTheSession() {
        val workspace = newWorkspace()
        val session = open(pages, workspace)
        val slow = scope.async { session.render(PAGE, SLOW) }
        assertMarked(markIn(workspace), PAGE)

        process.link().stop(StopCause.Watchdog)

        assertThat(awaited(slow)).isEqualTo(Rendering.Ended)
        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(markIn(workspace).blamedFor(null)).isEqualTo(PAGE)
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
        val waiting = scope.async { sessions.open(InputRef(0), null, newWorkspace(), readsDocument) }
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
        val opening = scope.async { sessionsOf(slowProcess).open(InputRef(0), null, workspace, readsDocument) }
        assertMarked(markIn(workspace), RenderMark.OPENING)

        slowProcess.acquire().use { slowProcess.link().stop(StopCause.Watchdog) }

        assertThat(awaited(opening)).isEqualTo(Outcome.Failed(Failure.EngineStopped))
        assertThat(markIn(workspace).blamedFor(null)).isEqualTo(RenderMark.OPENING)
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

    /** La marque des passages de la session de [workspace], que le client lit. */
    private fun markIn(workspace: WorkspaceRef) = RenderMark(directoryOf(workspace))

    /** [mark] nomme [page] avant le délai : le passage a commencé, et dure. */
    private fun assertMarked(mark: RenderMark, page: Int) {
        assertThat(waitUntil(TIMEOUT_MILLIS) { mark.blamedFor(null) == page }).isTrue()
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
    }
}
