package com.pdftech.pdf_tech.engine.service

import android.content.ComponentName
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionDemand
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.renderOnlyReasonOf
import com.pdftech.pdf_tech.engine.client.wire
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionLoss
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DiskFullException
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.tom_roush.pdfbox.cos.COSName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * L'analyse d'une session de la visionneuse (D-062, B.4 ; [SessionHarness]).
 *
 * Son contrat (points 2 et 9) : l'issue, `analysed` ou `renderOnly`, dite une fois entre `opened` et `released`, jamais
 * à une session fermée ; gardée par l'écouteur de l'appli même arrivée avant sa session, et qui ne recouvre ni la
 * fermeture ni la fin.
 *
 * Son cœur (points 1, 4, 5 et 8), d'un processus à l'autre et, pour ce que la production ne laisse pas choisir (des
 * plafonds resserrés, un PdfRenderer qui compte autrement, les descripteurs du fichier), dans ce processus : les
 * pages reliées aux rangs d'un arbre régulier, et chaque autre issue, chacune pour sa raison ; le document de PdfBox
 * tenu jusqu'à la libération s'il est analysé, rendu avant l'issue sinon.
 *
 * Sa place (point 3) : une session analysée à la fois par processus, d'un processus à l'autre ; et, dans ce processus,
 * avec un tenant de test dans sa place analysée, l'attente derrière une session qui se ferme, le refus immédiat
 * derrière une qui reste, l'attente qui cesse à la fermeture.
 *
 * Son chien de garde (point 6), par une analyse que `:probe` bloque ([ProbeAnalysis]) : un rendu servi pendant ce
 * temps ; fermée, la session libérée si l'analyse lit son point d'annulation, `:probe` arrêté sinon. Le tas épuisé
 * pendant l'analyse (point 10), `:probe` arrêté par le client. Les noms de PdfBox (point 11) : gardés sous une session
 * analysée, oubliés à sa libération.
 */
internal class SessionAnalysisTest : SessionHarness() {
    // Les sessions servies ici par [openedHere], fermées et libérées après chaque test, même échoué : la place analysée
    // de ce processus reste libre pour le suivant.
    private val sessionsHere = CopyOnWriteArrayList<Recorder>()

    /** PdfBox s'ouvre aussi dans ce processus, pour les sessions qui y sont servies. */
    @Before
    fun initPdfBox() {
        PdfBoxSetup.init(context)
    }

    @After
    fun releaseSessionsHere() {
        sessionsHere.forEach { recorder ->
            awaited(recorder.opened).close()
            awaited(recorder.released)
        }
    }

    /** Ouverte sans analyse, une session est `RenderOnly(NOT_ASKED)`, et ses pages se rendent (point 2). */
    @Test
    fun aSessionOpenedWithoutAnalysisIsRenderOnlyAndRenders() {
        val session = open(analysis = false)

        assertThat(analysed(session)).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.NOT_ASKED))
        assertRendersAsPdfRenderer(session)
    }

    /** Ouverte avec analyse, une session saine est `Analysed`, et ses pages se rendent (points 1, 5 et 8). */
    @Test
    fun aSoundSessionOpenedWithAnalysisIsAnalysedAndRenders() {
        val session = open(analysis = true)

        assertThat(analysed(session)).isEqualTo(SessionState.Analysed)
        assertRendersAsPdfRenderer(session)
    }

    /** Par le binder du service : `opened`, l'issue, puis `released` ; une issue, et une seule (points 1 et 9). */
    @Test
    fun theOutcomeComesOnceBetweenOpenedAndReleased() {
        assertThat(callsThroughTheService(rawRequest())).containsExactly(OPENED, NOT_ASKED, RELEASED).inOrder()
    }

    /** De même pour une session analysée : `analysed` entre `opened` et `released` (points 1 et 9). */
    @Test
    fun anAnalysedSessionSaysSoBetweenOpenedAndReleased() {
        assertThat(callsThroughTheService(rawRequest(analysis = true))).containsExactly(OPENED, ANALYSED, RELEASED).inOrder()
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

    /**
     * La perte dite par `:pdf` ferme la session de l'appli, même dite avant qu'elle existe, et en est la fin (C.1,
     * point 4) : à sa libération, comme à la mort de `:probe` ; la première dite compte.
     */
    @Test
    fun aLossThatTheEngineTellsIsTheEndOfItsSession() = withLink { link ->
        checkNotNull(runBlocking { withTimeout(TIMEOUT_MILLIS) { link.ready() } })
        val releasedListener = SessionListener(link).apply { originalChanged() }
        val released = clientSession(link, releasedListener) {}
        val stoppedListener = SessionListener(link)
        val stopped = clientSession(link, stoppedListener) {}
        assertThat(released.state.value).isEqualTo(SessionState.Closing)
        assertThat(stopped.state.value).isEqualTo(SessionState.Analysing)

        releasedListener.released()
        stoppedListener.originalChanged()
        stoppedListener.exhausted()

        assertThat(ended(released)).isEqualTo(SessionState.Ended(SessionLoss.OriginalChanged))
        assertThat(ended(stopped)).isEqualTo(SessionState.Ended(SessionLoss.OriginalChanged))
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

    /**
     * Un arbre irrégulier que PdfRenderer ouvre, le cas `enfant-entier-count` de `PageTreeOracleTest` : deux rangs
     * pour lui, la page 3 puis un rang qui ne s'ouvre pas, deux places pour `PageTree`, les pages 3 et 5. Les comptes
     * sont égaux, l'arbre ne l'est pas : `RANKS` (point 8).
     */
    @Test
    fun anIrregularTreeIsRenderOnlyForItsRanks() {
        val file = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R 9 5 0 R] /Count 2 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>")
            .put(5, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 220 300] >>")
            .write(File(directoryOf(newWorkspace()), "enfant-entier-count.pdf"))

        assertThat(servedHere(opener(file)).outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.RANKS}")
    }

    /** Un arbre régulier dont PdfRenderer compte une page de plus : ses rangs ne se relient pas, `RANKS` (point 8). */
    @Test
    fun ranksThatPdfRendererCountsOtherwiseAreRenderOnly() {
        val seen = servedHere(rules = rulesInThisProcess(raster = OnePageMore))

        assertThat(seen.outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.RANKS}")
    }

    /** Un document que PdfRenderer ouvre et que PdfBox refuse, ici sur un faux mot de passe : `UNREADABLE` (point 5). */
    @Test
    fun aDocumentThatPdfBoxRefusesIsRenderOnlyAsUnreadable() {
        val ownerOnly = opener(Corpus.file("chiffre-proprietaire-seul.pdf"))

        val seen = servedHere(ownerOnly, password = Password("pas le bon"))

        assertThat(seen.outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.UNREADABLE}")
    }

    /**
     * Une cause hors du document pendant l'analyse ne perd pas la session (D-062, « Précisions de C », C.1, point 1) :
     * l'entrée qui ne se lit plus la laisse pour le rendu seul (`READ_FAILED`), le disque plein de même (`NO_SPACE`),
     * et ses pages se rendent toujours.
     */
    @Test
    fun aCauseOutsideTheDocumentLeavesTheSessionForRenderingOnly() {
        val causes = mapOf(
            RenderOnlyReason.READ_FAILED to InputReadException(IOException("lecture en échec")),
            RenderOnlyReason.NO_SPACE to DiskFullException(IOException("disque plein")),
        )
        for ((reason, thrown) in causes) {
            val failing = PdfBoxOpener { channel, _, _, _ ->
                channel.close()
                throw thrown
            }
            val recorder = Recorder()
            servedInThisProcess(recorder, rawRequest(analysis = true), rules = rulesInThisProcess(pdfBox = failing))
            val remote = awaited(recorder.opened)

            assertWithMessage("$reason").that(outcomeOf(recorder)).isEqualTo("$RENDER_ONLY $reason")
            val rendered = remote.render(0, FRAME).result
            assertWithMessage("$reason").that(rendered).isInstanceOf(RenderResult.Rendered::class.java)
            (rendered as RenderResult.Rendered).image.recycle()
            remote.close()
            awaited(recorder.released)
        }
    }

    /**
     * L'original changé avant l'analyse (C.1, point 4), ici pendant que PdfRenderer l'ouvrait : PdfBox ne le lit pas, et
     * la session, perdue, se libère d'elle-même, sans issue.
     */
    @Test
    fun anOriginalChangedBeforeItsAnalysisIsNotReadByPdfBox() {
        val original = changeable()
        val read = AtomicInteger()
        val rules = rulesInThisProcess(
            raster = TestOpener(beforeOriginal = { redate(original) }),
            pdfBox = PdfBoxOpener { channel, password, memory, checkpoint ->
                read.incrementAndGet()
                DocumentOpener.open(channel, password, memory, checkpoint)
            },
        )

        assertThat(callsOfALostSession(original, rules)).containsExactly(OPENED, ORIGINAL_CHANGED, RELEASED).inOrder()
        assertThat(read.get()).isEqualTo(0)
    }

    /**
     * L'original changé pendant que PdfBox le lisait (C.1, point 4) : l'issue ne vaut rien, une analyse comme une lecture
     * en échec. La session est perdue, sans issue, et se libère d'elle-même.
     */
    @Test
    fun anOriginalChangedDuringItsAnalysisHasNoOutcome() {
        val outcomes = mapOf<String, PdfBoxOpener>(
            "analysée" to PdfBoxOpener(DocumentOpener::open),
            "illisible" to PdfBoxOpener { channel, _, _, _ ->
                channel.close()
                throw InputReadException(IOException("fichier raccourci"))
            },
        )
        for ((outcome, opener) in outcomes) {
            val original = changeable()
            val changing = PdfBoxOpener { channel, password, memory, checkpoint ->
                redate(original)
                opener.open(channel, password, memory, checkpoint)
            }

            val calls = callsOfALostSession(original, rulesInThisProcess(pdfBox = changing))

            assertWithMessage(outcome).that(calls).containsExactly(OPENED, ORIGINAL_CHANGED, RELEASED).inOrder()
        }
    }

    /**
     * L'original changé pendant l'ouverture d'une session qui ne s'analyse pas (C.1, point 4), non demandée ou la place
     * prise : elle est perdue de même, car la copie réécrite qu'elle montre a pu se lire pendant le changement.
     */
    @Test
    fun anOriginalChangedUnderASessionWithoutAnalysisLosesItToo() = whileHeld(Holding(leaves = false)) {
        for (analysis in listOf(false, true)) {
            val original = changeable()
            val rules = rulesInThisProcess(raster = TestOpener(beforeOriginal = { redate(original) }))

            val calls = callsOfALostSession(original, rules, analysis)

            assertWithMessage("analyse demandée : $analysis").that(calls).containsExactly(OPENED, ORIGINAL_CHANGED, RELEASED).inOrder()
        }
    }

    /**
     * L'original changé pendant une analyse qui dort sans lire son point d'annulation (C.1, point 4) : `:pdf` ne peut pas
     * libérer la session qu'il perd, et l'appli ne l'a pas fermée. La perte la ferme chez l'appli aussi : le chien de
     * garde arrête `:probe`, et la perte reste la raison de la fin.
     */
    @Test
    fun anOriginalChangedUnderADeafAnalysisStillEndsItsSession() {
        val original = changeable()
        val session = openWhileAnalysing(ProbeAnalysis.DEAF, original)

        redate(original)
        assertThat(render(session, 0, FRAME)).isEqualTo(Rendering.Ended)

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OriginalChanged))
    }

    /** Un document plus grand que le plafond de l'analyse : la passe d'avant PdfBox le dit `TOO_LARGE` (point 4). */
    @Test
    fun aDocumentOverTheSizeOfTheAnalysisIsRenderOnlyAsTooLarge() {
        val smaller = document.length() - 1
        val limits = tightened(inputBytes = smaller, encryptedInputBytes = smaller)

        val seen = servedHere(rules = rulesInThisProcess(analysisLimits = limits))

        assertThat(seen.outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.TOO_LARGE}")
    }

    /** Un document de plus de pages que le plafond de l'analyse : `TOO_LARGE` (point 4). */
    @Test
    fun aDocumentOverThePagesOfTheAnalysisIsRenderOnlyAsTooLarge() {
        val pages = rendererOf(document).use { it.pageCount }
        val limits = tightened(pages = pages - 1L)

        val seen = servedHere(rules = rulesInThisProcess(analysisLimits = limits))

        assertThat(seen.outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.TOO_LARGE}")
    }

    /**
     * PdfBox tient son propre descripteur du fichier (point 5) : analysé, jusqu'à la libération ; rendu seulement, il
     * l'a rendu avant l'issue. Libérée, la session n'en laisse aucun.
     */
    @Test
    fun pdfBoxHoldsTheFileUntilReleasedOnlyWhenAnalysed() {
        val before = descriptorsOf(document)

        val analysed = servedHere()
        val renderOnly = servedHere(rules = rulesInThisProcess(raster = OnePageMore))

        assertThat(analysed.outcome).isEqualTo(ANALYSED)
        assertThat(renderOnly.outcome).isEqualTo("$RENDER_ONLY ${RenderOnlyReason.RANKS}")
        assertThat(analysed.descriptors).isEqualTo(renderOnly.descriptors + 1)
        assertThat(descriptorsOf(document)).isEqualTo(before)
    }

    /**
     * Une session analysée à la fois dans `:probe` (point 3) : la seconde, la première restée ouverte, est
     * `PLACE_TAKEN`, et se rend ; fermée, elle ne rend pas la place qu'elle ne tient pas ; la première fermée, la place
     * revient à la suivante. Chaque issue est attendue avant d'ouvrir la session suivante : aucune course entre leurs fils.
     */
    @Test
    fun oneSessionAtATimeIsAnalysedInAProcess() {
        val first = open(analysis = true)
        assertThat(analysed(first)).isEqualTo(SessionState.Analysed)
        val second = open(analysis = true)
        assertThat(analysed(second)).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.PLACE_TAKEN))
        assertRendersAsPdfRenderer(second)

        second.close()
        ended(second)
        val third = open(analysis = true)
        assertThat(analysed(third)).isEqualTo(SessionState.RenderOnly(RenderOnlyReason.PLACE_TAKEN))

        listOf(third, first).onEach(Session::close).forEach(::ended)
        assertThat(analysed(open(analysis = true))).isEqualTo(SessionState.Analysed)
    }

    /** Tenue par une session qui reste ouverte, la place est refusée tout de suite, sans son attente (point 3). */
    @Test
    fun aPlaceHeldByASessionThatStaysIsRefusedAtOnce() = whileHeld(Holding(leaves = false)) {
        val recorder = openedHere()

        val waited = elapsedMillis { outcomeOf(recorder) }

        assertThat(recorder.calls).containsExactly(OPENED, PLACE_TAKEN).inOrder()
        assertThat(waited).isLessThan(AT_ONCE_MILLIS)
    }

    /**
     * Tenue par une session qui se ferme, la place s'attend (point 3) : rendue, l'analyse la prend, et la session est
     * analysée. Le tenant compte ses lectures : lu, il a été trouvé sur le départ sous le verrou de la place, et
     * l'analyse attend avant qu'il la rende.
     */
    @Test
    fun aPlaceHeldByASessionThatLeavesIsAwaited() {
        val leaving = Holding(leaves = true)

        val recorder = whileHeld(leaving) {
            openedHere().also { assertThat(waitUntil(TIMEOUT_MILLIS) { leaving.asked.get() > 0 }).isTrue() }
        }

        assertThat(outcomeOf(recorder)).isEqualTo(ANALYSED)
    }

    /**
     * Fermée pendant qu'elle attend la place, une session cesse d'attendre (point 3) : elle est libérée tout de suite,
     * sans issue, la place restée à son tenant.
     */
    @Test
    fun aSessionClosedWhileAwaitingThePlaceIsReleasedAtOnce() {
        val leaving = Holding(leaves = true)

        whileHeld(leaving) {
            val recorder = openedHere()
            assertThat(waitUntil(TIMEOUT_MILLIS) { leaving.asked.get() > 0 }).isTrue()

            val waited = elapsedMillis {
                awaited(recorder.opened).close()
                awaited(recorder.released)
            }

            assertThat(recorder.calls).containsExactly(OPENED, RELEASED).inOrder()
            assertThat(waited).isLessThan(AT_ONCE_MILLIS)
        }
    }

    /**
     * Une analyse en cours ne prend pas le verrou de rendu (point 1) : pendant qu'elle boucle sur son point d'annulation,
     * la session reste `Analysing`, et ses pages se rendent.
     */
    @Test
    fun aPageRendersWhileTheAnalysisRuns() {
        val session = openWhileAnalysing(ProbeAnalysis.LOOPS)

        assertRendersAsPdfRenderer(session)
        assertThat(session.state.value).isEqualTo(SessionState.Analysing)
    }

    /** Fermée pendant que son analyse boucle sur son point d'annulation, la session est libérée, sans chien de garde. */
    @Test
    fun aSessionClosedDuringItsAnalysisIsReleased() {
        val session = openWhileAnalysing(ProbeAnalysis.LOOPS)

        session.close()

        assertThat(ended(session)).isEqualTo(SessionState.Ended(null))
    }

    /**
     * Fermée pendant que son analyse dort sans lire son point d'annulation, la session garderait ses places sans fin : le
     * chien de garde arrête `:probe` (point 6), la session finit `EngineStopped`, et une suivante est analysée par un
     * `:probe` neuf.
     */
    @Test
    fun aSessionWhoseAnalysisIgnoresItsCloseGetsTheEngineStopped() {
        val session = openWhileAnalysing(ProbeAnalysis.DEAF)

        session.close()

        assertThat(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
        assertThat(analysed(open(analysis = true))).isEqualTo(SessionState.Analysed)
    }

    /**
     * Le tas épuisé pendant l'analyse (point 10), sous ses deux formes : le client l'apprend, à la place de l'issue, et
     * arrête `:probe`, que la sonde patiente ne quitterait jamais d'elle-même. La session finit `OutOfMemory`, perte
     * imputée à elle seule (C.1, point 3) : l'autre session ouverte finit `EngineStopped`. Une suivante est analysée
     * par un `:probe` neuf, puis fermée : la sonde patiente partage `:probe`, et ses deux places (`MAX_SESSIONS`). Que
     * `exhausted` arrive avant ou après la `ClientSession`, l'ordre se joue de lui-même.
     */
    @Test
    fun anAnalysisThatExhaustsTheHeapGetsTheEngineStoppedByTheClient() {
        val patient = sessionsOf(EngineProcess(context, ComponentName(context, PatientProbeService::class.java)))
        for (form in listOf(ProbeAnalysis.EXHAUSTS, ProbeAnalysis.EXHAUSTS_DISGUISED)) {
            val other = open(client = patient)
            val session = open(client = patient, analysis = true, password = form)

            assertWithMessage(form.text).that(ended(session)).isEqualTo(SessionState.Ended(SessionLoss.OutOfMemory))
            assertWithMessage(form.text).that(ended(other)).isEqualTo(SessionState.Ended(SessionLoss.EngineStopped))
            val next = open(analysis = true)
            assertThat(analysed(next)).isEqualTo(SessionState.Analysed)
            next.close()
            ended(next)
        }
    }

    /**
     * L'analyse qui épuise le tas le dit au processus AVANT de rendre sa place : la session qui l'attend la prendrait sinon
     * dans un processus encore réputé sain, et y commencerait la sienne. Ici, rien n'est vraiment épuisé.
     */
    @Test
    fun anExhaustedAnalysisSaysSoBeforeGivingItsPlace() {
        val heldWhenSaid = mutableListOf<Boolean>()
        val exhausting = PdfBoxOpener { channel, _, _, _ ->
            channel.close()
            throw OutOfMemoryError("tas épuisé")
        }
        val recorder = Recorder()
        val analysis = SessionAnalysis(
            rawRequest(analysis = true),
            rulesInThisProcess(pdfBox = exhausting),
            recorder,
            open = { true },
            originalChanged = {},
            exhausted = { heldWhenSaid.add(!isPlaceFree()) },
        )

        ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY).use { file ->
            analysis.run(SessionInput.Readable(file, FileStamp.of(file)), workspacesHere().resolve(newWorkspace()), rasterPages = 1)
        }

        assertThat(heldWhenSaid).containsExactly(true)
        assertThat(isPlaceFree()).isTrue()
        assertThat(recorder.calls).containsExactly(EXHAUSTED)
    }

    /**
     * Un autre travail épuise le processus pendant qu'une session s'ouvre : son analyse ne commence pas, et la session n'en dit
     * rien, le client arrêtant déjà `:pdf`. La tâche passe après l'analyse, sur le même fil : sa fin dit l'analyse passée.
     */
    @Test
    fun anAnalysisDoesNotStartInAnExhaustedEngine() = onAPatientProbe(ExhaustedOpeningProbeService::class.java) { engine, _ ->
        InputSource(listOf(InputRef(0)), readsDocument).use { source ->
            val recorder = Recorder()
            engine.openSession(rawRequest(analysis = true), source, recorder)
            val remote = awaited(recorder.opened)
            val behind = HeldTask()
            remote.start(SessionTaskRequest(1, SessionDemand.Text(0)), behind)
            assertThat(awaited(behind.end)).isEqualTo(SessionTaskEnd.Unavailable)

            remote.close()
            awaited(recorder.released)

            assertThat(recorder.calls).containsExactly(OPENED, RELEASED).inOrder()
        }
    }

    /**
     * Les noms qu'une tâche laisse à PdfBox s'oublient à sa fin, même sous une session analysée, qui lit encore son
     * document (C.3.2) : la table ne grossit pas avec les tâches.
     */
    @Test
    fun theNamesAJobLeavesToPdfBoxAreForgottenUnderAnAnalysedSession() {
        val session = open(analysis = true)
        assertThat(analysed(session)).isEqualTo(SessionState.Analysed)
        val pid = checkNotNull(pidOf(PROBE))
        val left = workspaceOf(Probe.LEAVES_A_NAME)
        assertThat(outcome(Probe.LEAVES_A_NAME.request(left))).isInstanceOf(Outcome.Done::class.java)

        val looked = workspaceOf(Probe.LOOKS_FOR_THE_NAME)
        assertThat(outcome(Probe.LOOKS_FOR_THE_NAME.request(looked))).isInstanceOf(Outcome.Done::class.java)

        assertThat(pidOf(PROBE)).isEqualTo(pid)
        assertThat(session.state.value).isEqualTo(SessionState.Analysed)
        assertThat(seenIn(left)).containsExactly("gardé")
        assertThat(seenIn(looked)).containsExactly("oublié")
    }

    /**
     * Les noms que l'analyse d'une session laisse à PdfBox s'oublient à sa libération, sans attendre la fin d'une tâche.
     * Le vidage est posté sur le fil des outils avant que la place se dise libérée : le travail mis derrière lui le voit
     * fait.
     */
    @Test
    fun theNamesAnAnalysisLeavesToPdfBoxAreForgottenWhenItsSessionEnds() {
        val recorder = Recorder()
        val naming = PdfBoxOpener { channel, password, memory, checkpoint ->
            COSName.getPDFName(LEFT_NAME)
            DocumentOpener.open(channel, password, memory, checkpoint)
        }
        val seen = mutableListOf<String>()

        servedInThisProcess(recorder, rawRequest(analysis = true), rules = rulesInThisProcess(pdfBox = naming))
        val remote = awaited(recorder.opened)
        outcomeOf(recorder)
        seen += whetherPdfBoxKeeps(LEFT_NAME)
        remote.close()
        awaited(recorder.released)
        val behind = CountDownLatch(1)
        EngineRuntime.toolThread.execute(behind::countDown)
        assertThat(behind.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue()
        seen += whetherPdfBoxKeeps(LEFT_NAME)

        assertThat(seen).containsExactly("gardé", "oublié").inOrder()
    }

    /** Une session de [file] analysée par `:probe` avec [password], son analyse entrée dans sa boucle ([ProbeAnalysis]). */
    private fun openWhileAnalysing(password: Password, file: File = document): Session {
        val workspace = newWorkspace()
        val session = open(file, workspace, analysis = true, password = password)
        val blocked = { directoryOf(workspace).walk().any { it.name == ProbeAnalysis.BLOCKED } }
        assertThat(waitUntil(TIMEOUT_MILLIS, blocked)).isTrue()
        return session
    }

    /** Les appels que reçoit un écouteur brut d'une session ouverte par le binder du service selon [request], puis fermée. */
    private fun callsThroughTheService(request: SessionRequest): List<String> {
        val recorder = Recorder()
        withLink { link ->
            InputSource(listOf(InputRef(0)), readsDocument).use { source ->
                val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
                engine.openSession(request, source, recorder)
                val remote = awaited(recorder.opened)
                outcomeOf(recorder)

                remote.close()
                awaited(recorder.released)
            }
        }
        Thread.sleep(MARGIN_MILLIS)
        return recorder.calls
    }

    /**
     * Une session de ce que donne [inputs], analysée dans ce processus selon [rules], avec [password] : son issue, et les
     * descripteurs du [document] que le processus tient une fois l'issue reçue ; puis fermée, et libérée.
     */
    private fun servedHere(
        inputs: InputOpener = readsDocument,
        rules: SessionRules = rulesInThisProcess(),
        password: Password? = null,
    ): Served {
        val recorder = Recorder()
        servedInThisProcess(recorder, rawRequest(analysis = true, password = password), inputs, rules)
        val remote = awaited(recorder.opened)
        val served = Served(outcomeOf(recorder), descriptorsOf(document))

        remote.close()
        awaited(recorder.released)
        return served
    }

    /** Les appels d'une session de [file] servie dans ce processus selon [rules], qui se libère sans être fermée. */
    private fun callsOfALostSession(file: File, rules: SessionRules, analysis: Boolean = true): List<String> {
        val recorder = Recorder()
        servedInThisProcess(recorder, rawRequest(analysis = analysis), opener(file), rules)
        awaited(recorder.released)
        return recorder.calls
    }

    /**
     * Une session analysée dans ce processus, qui attend la place analysée au plus [PLACE_WAIT_MILLIS] : son écouteur,
     * une fois `opened` reçu. Elle sera fermée et libérée après le test ([releaseSessionsHere]).
     */
    private fun openedHere(): Recorder = Recorder().also { recorder ->
        sessionsHere += recorder
        servedInThisProcess(recorder, rawRequest(analysis = true), rules = rulesInThisProcess(placeWaitMillis = PLACE_WAIT_MILLIS))
        awaited(recorder.opened)
    }

    /** L'issue que [recorder] reçoit après `opened`, qui doit venir. */
    private fun outcomeOf(recorder: Recorder): String {
        assertThat(waitUntil(TIMEOUT_MILLIS) { recorder.calls.size > 1 }).isTrue()
        return recorder.calls[1]
    }

    /** [test], pendant que [holder] tient la place analysée de ce processus ; rendue ensuite, même sur un échec. */
    private inline fun <T> whileHeld(holder: Holding, test: () -> T): T {
        check(EngineRuntime.analysedPlace.take(holder, 0) { false }) { "place analysée déjà tenue" }
        try {
            return test()
        } finally {
            EngineRuntime.analysedPlace.give(holder)
        }
    }

    /** Personne ne tient la place analysée de ce processus. */
    private fun isPlaceFree(): Boolean {
        val taker = Holding(leaves = false)
        return EngineRuntime.analysedPlace.take(taker, 0) { false }.also { EngineRuntime.analysedPlace.give(taker) }
    }

    /** Un tenant de test de la place analysée, qui s'en va si [leaves], et compte les fois qu'elle le lui demande. */
    private class Holding(private val leaves: Boolean) : AnalysedPlace.Holder {
        val asked = AtomicInteger()

        override val leaving: Boolean get() = leaves.also { asked.incrementAndGet() }
    }

    /** Les descripteurs de ce processus ouverts sur [file]. */
    private fun descriptorsOf(file: File): Int {
        val target = file.canonicalPath
        return File("/proc/self/fd").listFiles().orEmpty().count { descriptor ->
            try {
                Os.readlink(descriptor.path) == target
            } catch (expected: ErrnoException) {
                false
            }
        }
    }

    /** Ce qu'une session servie dans ce processus a dit de son analyse, et les descripteurs alors ouverts. */
    private class Served(val outcome: String, val descriptors: Int)

    /** PdfRenderer, qui compte une page de plus que celles qu'il ouvre. */
    private object OnePageMore : RasterOpener {
        override val isSpoiled: Boolean get() = PdfRendererOpener.isSpoiled

        override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening =
            when (val opening = PdfRendererOpener.open(file, password)) {
                is RasterOpening.Opened -> RasterOpening.Opened(Miscounted(opening.document), opening.firstPage)
                RasterOpening.Encrypted, RasterOpening.Unreadable, RasterOpening.Lost -> opening
            }

        private class Miscounted(document: RasterDocument) : RasterDocument by document {
            override val pages: Int = document.pages + 1
        }
    }

    /** Un écouteur brut, qui note les appels de `:pdf` dans leur ordre ; [closesOnOpened], il ferme la session dans `opened`. */
    private class Recorder(private val closesOnOpened: Boolean = false) : ISessionListener.Stub() {
        val calls = CopyOnWriteArrayList<String>()
        val opened = CompletableDeferred<ISession>()
        val released = CompletableDeferred<Unit>()

        override fun opened(session: ISession, pages: Int, firstPage: PageSize, hidesRevisions: Boolean) {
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

        override fun exhausted() {
            calls += EXHAUSTED
        }

        override fun originalChanged() {
            calls += ORIGINAL_CHANGED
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
        const val PLACE_TAKEN = "$RENDER_ONLY PLACE_TAKEN"
        const val EXHAUSTED = "exhausted"
        const val ORIGINAL_CHANGED = "originalChanged"
        const val RELEASED = "released"

        /** L'attente de la place analysée d'une session servie ici : bien plus longue que ce qui doit venir tout de suite. */
        const val PLACE_WAIT_MILLIS = 10_000L
        const val AT_ONCE_MILLIS = PLACE_WAIT_MILLIS / 2
    }
}
