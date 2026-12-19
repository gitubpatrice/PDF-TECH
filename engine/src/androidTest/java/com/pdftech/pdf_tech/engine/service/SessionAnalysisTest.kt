package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.renderOnlyReasonOf
import com.pdftech.pdf_tech.engine.client.wire
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * L'analyse d'une session de la visionneuse d'un processus à l'autre (D-062, B.4 ; [SessionHarness]). Son contrat
 * (points 2 et 9) : l'issue, `analysed` ou `renderOnly`, dite une fois entre `opened` et `released`, jamais à une
 * session fermée ; gardée par l'écouteur de l'appli même arrivée avant sa session, et qui ne recouvre ni la fermeture
 * ni la fin.
 */
internal class SessionAnalysisTest : SessionHarness() {
    /** Ouverte sans analyse, une session est `RenderOnly(NOT_ASKED)`, et ses pages se rendent (point 2). */
    @Test
    fun aSessionOpenedWithoutAnalysisIsRenderOnlyAndRenders() {
        val session = open(analysis = false)

        assertThat(analysed(session)).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.NOT_ASKED))
        assertRendersAsPdfRenderer(session)
    }

    /** Par le binder du service : `opened`, l'issue, puis `released` ; une issue, et une seule (points 1 et 9). */
    @Test
    fun theOutcomeComesOnceBetweenOpenedAndReleased() = withLink { link ->
        val recorder = Recorder()
        InputSource(listOf(InputRef(0)), readsDocument).use { source ->
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            engine.openSession(rawRequest(), source, recorder)
            val remote = awaited(recorder.opened)
            assertThat(waitUntil(TIMEOUT_MILLIS) { recorder.calls.size > 1 }).isTrue()

            remote.close()
            awaited(recorder.released)
        }
        Thread.sleep(MARGIN_MILLIS)

        assertThat(recorder.calls).containsExactly(OPENED, NOT_ASKED, RELEASED).inOrder()
    }

    /**
     * Fermée avant que l'analyse commence, une session ne dit aucune issue : `released` suit `opened` (point 1). Dans ce
     * processus, où l'écouteur la ferme dans `opened`, avant de rendre la main au fil de la session.
     */
    @Test
    fun aSessionClosedBeforeItsAnalysisSaysNoOutcome() {
        val recorder = Recorder(closesOnOpened = true)

        servedInThisProcess(recorder)
        awaited(recorder.released)

        assertThat(recorder.calls).containsExactly(OPENED, RELEASED).inOrder()
    }

    /** L'issue arrivée avant la session de l'appli en est l'état de départ, comme un `PLACE_TAKEN` (point 9). */
    @Test
    fun anOutcomeArrivedBeforeTheSessionIsItsFirstState() = withLink { link ->
        val listener = SessionListener(link)
        listener.renderOnly(RenderOnlyReason.PLACE_TAKEN.wire)

        val session = clientSession(link, listener) {}

        assertThat(session.state.value).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.PLACE_TAKEN))
    }

    /** L'issue ne recouvre ni la fermeture, ni la fin, ni une première issue (point 9). */
    @Test
    fun anOutcomeCoversNeitherClosingNorTheEndNorAnotherOutcome() = withLink { link ->
        val closingListener = SessionListener(link)
        val closing = clientSession(link, closingListener) {}
        closing.close()
        val endedListener = SessionListener(link)
        val ended = clientSession(link, endedListener) {}
        endedListener.released()
        val firstListener = SessionListener(link)
        val first = clientSession(link, firstListener) {}
        firstListener.renderOnly(RenderOnlyReason.NOT_ASKED.wire)

        listOf(closingListener, endedListener, firstListener).forEach(SessionListener::analysed)

        assertThat(closing.state.value).isEqualTo(SessionState.Closing)
        assertThat(ended.state.value).isEqualTo(SessionState.Ended(null))
        assertThat(first.state.value).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.NOT_ASKED))
    }

    /** L'issue de l'analyse de [session], qui doit venir. */
    private fun analysed(session: Session): SessionState =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.state.first { it != SessionState.Analysing } } }

    /** Un écouteur brut, qui note les appels de `:pdf` dans leur ordre ; [closesOnOpened], il ferme la session dans `opened`. */
    private class Recorder(private val closesOnOpened: Boolean = false) : ISessionListener.Stub() {
        val calls = CopyOnWriteArrayList<String>()
        val opened = CompletableDeferred<ISession>()
        val released = CompletableDeferred<Unit>()

        override fun opened(session: ISession, pages: Int, firstPage: PageSize) {
            calls += OPENED
            if (closesOnOpened) session.close()
            opened.complete(session)
        }

        override fun notOpened(result: JobResult) {
            calls += "notOpened ${result.end}"
            opened.completeExceptionally(IllegalStateException("session non ouverte : ${result.end}"))
        }

        override fun analysed() {
            calls += ANALYSED
        }

        override fun renderOnly(reason: Int) {
            calls += "$RENDER_ONLY ${renderOnlyReasonOf(reason)}"
        }

        override fun released() {
            calls += RELEASED
            released.complete(Unit)
        }
    }

    private companion object {
        const val OPENED = "opened"
        const val ANALYSED = "analysed"
        const val RENDER_ONLY = "renderOnly"
        const val NOT_ASKED = "$RENDER_ONLY NOT_ASKED"
        const val RELEASED = "released"
    }
}
