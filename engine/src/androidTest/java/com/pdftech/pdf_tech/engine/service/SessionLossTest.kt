package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager.RunningAppProcessInfo
import android.content.ComponentName
import android.os.Process
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.EngineSessions
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.StopCause
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.Corpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
        val mark = RenderMark(directoryOf(workspace))
        assertThat(mark.blamedFor(null)).isNull()

        val slow = scope.async { session.render(PAGE, SLOW) }
        Thread.sleep(IN_FLIGHT_MILLIS)
        assertThat(mark.blamedFor(null)).isEqualTo(PAGE)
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
        Thread.sleep(IN_FLIGHT_MILLIS)

        process.link().stop(StopCause.Watchdog)

        assertThat(awaited(slow)).isEqualTo(Rendering.Ended)
        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(RenderMark(directoryOf(workspace)).blamedFor(null)).isEqualTo(PAGE)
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
        val fatal = EngineSessions(
            context,
            EngineProcess(context, ComponentName(context, FatalOpeningProbeService::class.java)),
            Dispatchers.IO,
            scope,
            GRACE_MILLIS,
        )

        assertThat(openOutcome(readsDocument, client = fatal)).isEqualTo(Outcome.Refused(listOf(Refusal.Unreadable)))
        assertThat(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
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

    private companion object {
        /** La page que les tests rendent, la deuxième du document. */
        const val PAGE = 1

        /** Le cadre que [ProbeRaster] rend en arrêtant `:probe`. */
        val DYING = PageFrame(ProbeRaster.DYING_WIDTH, maxPixels = ProbeRaster.DYING_WIDTH * 1_000L)

        /** Le cadre que [ProbeRaster] rend en levant. */
        val FAILING = PageFrame(ProbeRaster.FAILING_WIDTH, maxPixels = ProbeRaster.FAILING_WIDTH * 1_000L)
    }
}
