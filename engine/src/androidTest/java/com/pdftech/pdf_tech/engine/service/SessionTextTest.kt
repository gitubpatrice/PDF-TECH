package com.pdftech.pdf_tech.engine.service

import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionPart
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.Point
import com.pdftech.pdf_tech.engine.contract.Quad
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.contract.TextMatch
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.StaticTables
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.text.FoldedPage
import com.pdftech.pdf_tech.engine.text.PageWords
import com.pdftech.pdf_tech.engine.text.WordBreaker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Le texte d'une page à travers la frontière (D-062, D.2.3) : `:probe` lit, ce processus reçoit. Les croisements des tâches se
 * jouent un à un dans `SessionTasksTest` ; ici, ce que seul le vrai Binder, le vrai document ou une vraie mort montre.
 */
internal class SessionTextTest : SessionHarness() {
    @Before
    fun initPdfBox() {
        PdfBoxSetup.init(context)
    }

    /** Une page de bien plus de quatre morceaux : l'appli les accuse, et les reçoit tous, dans l'ordre. */
    @Test
    fun aLongPageArrivesWholeAndInOrder() {
        val file = longPage()
        val expected = wordsOf(file)
        assertThat(splitIntoParts(expected, SessionPart::Words).size).isGreaterThan(SessionTasks.MAX_IN_FLIGHT + 1)

        val read = text(open(file, analysis = true)) as PageText.Read

        assertThat(read.words).isEqualTo(expected)
        assertThat(read.isComplete).isTrue()
    }

    @Test
    fun aSessionThatOnlyRendersHasNoText() {
        assertThat(text(open(analysis = false))).isEqualTo(PageText.Unavailable)
    }

    @Test
    fun aClosedSessionHasNoText() {
        val session = open(analysis = true)
        session.close()
        ended(session)

        assertThat(text(session)).isEqualTo(PageText.Unavailable)
    }

    /** Un morceau de quatre envoyés sans accusé, par le binder seul ; puis la session se ferme sous la tâche suspendue. */
    @Test
    fun closingASessionEndsItsSuspendedText() {
        val listener = HeldListener()
        val held = HeldTask()
        servedByTheProbe(listener) { session ->
            session.start(SessionTaskRequest(1, SessionDemand.Text(0)), held)
            assertThat(waitUntil(TIMEOUT_MILLIS) { held.parts.get() == SessionTasks.MAX_IN_FLIGHT }).isTrue()

            session.close()

            assertThat(awaited(held.end)).isEqualTo(SessionTaskEnd.Unavailable)
            assertThat(held.parts.get()).isEqualTo(SessionTasks.MAX_IN_FLIGHT)
            awaited(listener.released)

            val late = HeldTask()
            session.start(SessionTaskRequest(2, SessionDemand.Text(0)), late)
            assertThat(awaited(late.end)).isEqualTo(SessionTaskEnd.Unavailable)
        }
    }

    /** Demandé pendant une analyse qui ne finit pas, un texte attend ; abandonné, il s'annule, et le moteur vit. */
    @Test
    fun aTextAbandonedWhileItWaitsIsCancelledWithoutStoppingTheEngine() {
        val session = open(analysis = true, password = ProbeAnalysis.LOOPS)
        val probe = pidOf(PROBE)

        runBlocking {
            val reading = async(start = CoroutineStart.UNDISPATCHED) { session.text(0) }
            // Le temps que la demande parte : annulée avant, elle ne laisserait rien à annuler dans `:probe`.
            delay(WAITING_MILLIS)
            reading.cancel()
            reading.join()
        }

        assertThat(waitUntil(2 * GRACE_MILLIS) { pidOf(PROBE) != probe }).isFalse()
        assertThat(session.state.value).isEqualTo(SessionState.Analysing)
    }

    /** Abandonné pendant qu'il se lit, il laisse la session servir le suivant. */
    @Test
    fun aTextAbandonedWhileItIsReadLeavesTheNext() {
        val file = longPage()
        val session = open(file, analysis = true)
        analysed(session)

        runBlocking {
            repeat(5) { round ->
                val reading = async(start = CoroutineStart.UNDISPATCHED) { session.text(0) }
                // À des moments étalés : la demande partie, la page en cours de lecture, des morceaux en vol.
                delay(round * 20L)
                reading.cancel()
                reading.join()
            }
        }

        assertThat((text(session) as PageText.Read).words).isEqualTo(wordsOf(file))
    }

    @Test
    fun aTextEndsWhenTheEngineDies() {
        val session = open(analysis = true, password = ProbeAnalysis.LOOPS)

        val read = runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                val reading = async(start = CoroutineStart.UNDISPATCHED) { session.text(0) }
                delay(WAITING_MILLIS)
                Process.killProcess(checkNotNull(pidOf(PROBE)))
                reading.await()
            }
        }

        assertThat(read).isEqualTo(PageText.Unavailable)
    }

    /** Le tas épuisé par une tâche : la session finit pour cette raison, et `:probe` s'arrête, comme dans l'analyse. */
    @Test
    fun aTextThatExhaustsTheHeapLosesTheSession() {
        val session = open(analysis = true, password = ProbeAnalysis.EXHAUSTS_LATER)
        assertThat(analysed(session)).isEqualTo(SessionState.Analysed)

        assertThat(text(session)).isEqualTo(PageText.Unavailable)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OutOfMemory))
    }

    /** L'original changé entre l'analyse et le texte : ce qu'on lirait n'est plus ce que l'on voit (C.1, point 4). */
    @Test
    fun aTextOfAChangedOriginalLosesTheSession() {
        val original = changeable()
        val session = open(original, analysis = true)
        assertThat(analysed(session)).isEqualTo(SessionState.Analysed)
        redate(original)

        assertThat(text(session)).isEqualTo(PageText.Unavailable)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OriginalChanged))
    }

    /** Sans outil, seul le pas d'une tâche vide ce qu'une page a laissé dans les tables statiques de PdfBox (D.2.1). */
    @Test
    fun whatATextLeftInTheTablesOfPdfBoxIsForgotten() {
        val listener = HeldListener()
        servedInThisProcess(listener, rawRequest(analysis = true), opener(longPage()))
        val session = awaited(listener.opened)
        val held = HeldTask()

        session.start(SessionTaskRequest(1, SessionDemand.Text(0)), held)
        assertThat(waitUntil(TIMEOUT_MILLIS) { held.parts.get() > 0 }).isTrue()

        assertThat(StaticTables.operators.keys).doesNotContain(STRAY)
        session.close()
        awaited(listener.released)
    }

    /** Un morceau que le Binder refuse : un texte à trou ne passe pas pour entier. */
    @Test
    fun aPartThatDoesNotLeaveEndsTheTaskAsAnError() {
        val refusing = object : ISessionTaskListener.Stub() {
            val end = CompletableDeferred<SessionTaskEnd>()

            override fun partial(part: TaskPart): Unit = throw RemoteException("tampon plein")

            override fun finished(end: TaskEnd) {
                this.end.complete(end.end)
            }
        }
        val tasks = SessionTasks(
            workOf = { SessionWork { _, _ -> error("le pas est donné") } },
            step = { _, _ -> SessionStep.Partial(SessionPart.Words(emptyList())) },
            post = Runnable::run,
        )

        tasks.start(SessionTaskRequest(1, SessionDemand.Text(0)), refusing)

        assertThat(awaited(refusing.end)).isEqualTo(SessionTaskEnd.Failed(Failure.Internal))
    }

    /** Chaque morceau tient sous sa borne sur le fil, le plus long des mots compris, et aucun mot ne se perd. */
    @Test
    fun everyPartFitsItsBoundOnTheWire() {
        val corner = Point(1f, 2f)
        val quad = Quad(corner, corner, corner, corner)
        val words = List(3_000) { PageWord("m$it", quad, startsLine = it % 2 == 0) } +
            List(20) { PageWord("é".repeat(WordBreaker.MAX_WORD), quad, startsLine = false) }

        val parts = splitIntoParts(words, SessionPart::Words)

        assertThat(parts.flatten()).isEqualTo(words)
        parts.map { bytesOf(SessionPart.Words(it)) }.let { sizes ->
            assertThat(sizes.max()).isAtMost(TaskPart.MAX_BYTES)
            // Un morceau de mots courts se remplit : sinon chaque mot ferait son aller et retour.
            assertThat(sizes.first()).isAtLeast(TaskPart.MAX_BYTES * 9 / 10)
        }
    }

    /** L'occurrence la plus longue tient seule dans un morceau : elle ne se coupe pas. */
    @Test
    fun theLongestOccurrenceFitsInAPart() {
        val corner = Point(1f, 2f)
        val match = TextMatch(List(FoldedPage.MAX_QUADS) { Quad(corner, corner, corner, corner) })

        assertThat(bytesOf(SessionPart.Matches(1, listOf(match), isComplete = true, endsPage = true))).isAtMost(TaskPart.MAX_BYTES)
    }

    private fun text(session: Session): PageText = runBlocking { withTimeout(TIMEOUT_MILLIS) { session.text(0) } }

    /** [test] sur le binder d'une session analysée de [longPage] dans `:probe`, que [listener] écoute, sans le client. */
    private fun servedByTheProbe(listener: HeldListener, test: (ISession) -> Unit) = withLink { link ->
        val inputs = InputSource(listOf(InputRef(0)), opener(longPage()))
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) { link.submit { it.openSession(rawRequest(analysis = true), inputs, listener) } }
        }
        test(awaited(listener.opened))
    }

    private fun bytesOf(part: SessionPart): Int {
        val parcel = Parcel.obtain()
        try {
            TaskPart(part).writeToParcel(parcel, 0)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    /** Ce que le moteur lit de la seule page de [file], dans ce processus. */
    private fun wordsOf(file: File): List<PageWord> = TestOpenings.opened(file, directoryOf(newWorkspace())).use { opened ->
        val page = PageTree.of(opened.document.documentCatalog.cosObject) {}.slots.single()
        PageWords(opened, PAGE_CHARACTERS).of(page) {}.words
    }

    /**
     * Une page d'un opérateur hors norme, [STRAY], et de [WORDS] mots, sous la borne de taille de la sonde : un formulaire de
     * cent mots, dessiné autant qu'il faut.
     */
    private fun longPage(): File {
        val line = (1..WORDS_OF_A_FORM).joinToString(" ") { "mot$it" }
        val form = "BT /H 1 Tf 0 0 Td ($line) Tj ET"
        val content = "$STRAY " + (1..WORDS / WORDS_OF_A_FORM).joinToString(" ") { "q 1 0 0 1 10 ${it * 5} cm /F0 Do Q" }
        return ContentPdf.document(content, more = "/Type /Page").put(ContentPdf.FORM, ContentPdf.form(form))
            .write(File(directoryOf(newWorkspace()), "longue.pdf"))
    }

    /** L'écouteur d'une tâche qui n'accuse rien. */
    private class HeldTask : ISessionTaskListener.Stub() {
        val parts = AtomicInteger()
        val end = CompletableDeferred<SessionTaskEnd>()

        override fun partial(part: TaskPart) {
            parts.incrementAndGet()
        }

        override fun finished(end: TaskEnd) {
            this.end.complete(end.end)
        }
    }

    private companion object {
        const val WORDS_OF_A_FORM = 100
        const val WORDS = 5_000
        const val STRAY = "zz"
    }
}
