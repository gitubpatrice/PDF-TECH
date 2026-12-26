package com.pdftech.pdf_tech.engine.service

import android.os.SystemClock
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.Passage
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.measure.Measures
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * L'échéance d'un rendu, mesurée (D-062, B.3, point 2) : la règle de B7 la veut quatre fois le plus long appel entier
 * (l'attente du verrou, le rendu, l'envoi et la réception), sur l'appareil le plus lent mesuré.
 *
 * Chaque document des deux corpus (le versionné, et le réel, poussé sur l'appareil) est ouvert, et chacune de ses pages
 * rendue une fois à un million de pixels, pour les classer. Les [CANDIDATES] pages les plus lentes sont rendues une fois
 * au plafond de pixels ([PageFit.MAX_PIXELS]) : une page lente à un million ne l'est pas forcément au plafond. Les
 * [SLOWEST] plus lentes au plafond y sont ensuite rendues [REPEATS] fois chacune, de trois façons :
 * - l'appel seul, par une session du vrai service, dans `:pdf` ;
 * - le rendu natif seul, par PdfRenderer dans ce processus : la page ouverte, l'image, le dessin, ce que `:pdf` fait
 *   sous sa marque ;
 * - l'appel pendant qu'une autre session rend au plafond la plus lente des pages seules : parti une fois sa marque
 *   posée, il attend le verrou qu'elle tient.
 * Enfin la plus lente des pages seules est rendue [REPEATS] fois pendant que s'ouvre, dans une autre session, le document
 * ouvert le plus lentement : l'ouverture tient aussi le verrou, sous sa marque ; et cette ouverture, faite seule ici par
 * PdfRenderer. L'envoi et la réception valent l'appel seul moins le rendu natif ; l'attente, l'appel sous concurrence
 * moins l'appel seul. Aucun crochet dans le code de production : les durées sont celles que l'appli verrait.
 *
 * Il tourne comme les mesures : sur demande (`-e mesures 1`), jamais dans un APK debuggable, et seulement avec le corpus
 * réel sur l'appareil. Le test tient `:pdf` lié du début à la fin, comme la visionneuse ouverte : aucune ouverture ne
 * compte le démarrage du service. Ses fiches s'exportent dans `partie-e/rendus/` (`classement.json`, `candidats.json`,
 * `rendus.json`, `ouverture.json`), que `tools/mesures_rendus.py` lit. Le test affirme que chaque rendu au plafond a
 * rendu son image.
 */
internal class RenderMeasuresTest : SessionHarness(EngineService::class.java) {
    /** Un client dont l'échéance n'arrête jamais `:pdf` pendant une mesure : c'est elle qui se mesure. */
    private val measuring = sessionsOf(process, renderMillis = PATIENT_MILLIS)

    @Test
    fun theSlowestPagesOfBothCorporaAtTheCap() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        CorpusPart.REAL.assumeOnTheDevice()
        val run = ProofExport.run(context, EXPORT)
        Measures.describeDevice(run)

        process.acquire().use { _ ->
            val documents = (Corpus.facts.keys + Corpus.realFacts.keys).sorted().map(::ranked)
            ProofExport.write(File(run, RANKING), documents.map(RankedDocument::json))
            val candidates = documents.flatMap(RankedDocument::pages).filter { it.issue == RENDERED }
                .sortedByDescending(RankedPage::nanos).take(CANDIDATES).map { atTheCap(it.page) }
            ProofExport.write(File(run, CAPPED_RANKING), candidates.map(RankedPage::json))
            val alone = candidates.filter { it.issue == RENDERED }.sortedByDescending(RankedPage::nanos).take(SLOWEST)
                .map { measuredAlone(it.page) }
            val heavy = alone.maxBy { it.calls.max() }.page
            val capped = alone.map { it.copy(concurrent = concurrent(it.page, heavy)) }
            ProofExport.write(File(run, FICHES), capped.map(CappedPage::json))
            val slowestOpening = documents.filter { it.outcome == DONE }.maxBy(RankedDocument::openingNanos)
            ProofExport.write(File(run, OPENING), listOf(behindTheOpening(slowestOpening.name, heavy).json()))

            val issues = candidates.map(RankedPage::issue) + capped.flatMap(CappedPage::issues)
            assertWithMessage("rendus au plafond sans image").that(issues.filter { it != RENDERED }).isEmpty()
        }
    }

    /** Le document [name] ouvert, et chacune de ses pages rendue une fois au cadre du classement ; aucune s'il ne s'ouvre pas. */
    private fun ranked(name: String): RankedDocument {
        val (outcome, openingNanos) = timed { openOutcome(opener(Corpus.file(name)), client = measuring) }
        val session = (outcome as? Outcome.Done)?.value
            ?: return RankedDocument(name, outcome.toString(), openingNanos, emptyList())
        val pages = mutableListOf<RankedPage>()
        for (page in 0 until session.pages) {
            val (rendering, nanos) = timed { rendered(session, page, RANK) }
            pages += RankedPage(CorpusPage(name, page), nanos, issueOf(rendering))
            // `:pdf` arrêté sur cette page : le reste du document n'est plus rendu.
            if (rendering == Rendering.Ended) break
        }
        closed(session)
        return RankedDocument(name, DONE, openingNanos, pages)
    }

    /** [page] rendue une fois au plafond, dans `:pdf` : le classement des candidats. */
    private fun atTheCap(page: CorpusPage): RankedPage {
        val session = open(page.file, client = measuring)
        val (rendering, nanos) = timed { rendered(session, page.page, CAP) }
        closed(session)
        return RankedPage(page, nanos, issueOf(rendering))
    }

    /** [page] rendue au plafond, [REPEATS] fois : l'appel seul, dans `:pdf`, puis le rendu natif seul, ici. */
    private fun measuredAlone(page: CorpusPage): CappedPage {
        val session = open(page.file, client = measuring)
        val calls = List(REPEATS) { timed { rendered(session, page.page, CAP) } }
        closed(session)
        var pixels = 0L
        val native = rendererOf(page.file).use { renderer ->
            List(REPEATS) {
                timed { reference(renderer, page.page, CAP).apply { pixels = width.toLong() * height }.recycle() }.second
            }
        }
        return CappedPage(page, pixels, calls.map { it.second }, native, calls.map { issueOf(it.first) })
    }

    /**
     * [page] rendue au plafond, [REPEATS] fois, chaque fois pendant que [heavy] se rend au plafond dans une autre
     * session : l'appel ne part qu'une fois la marque de [heavy] posée, le verrou tenu.
     */
    private fun concurrent(page: CorpusPage, heavy: CorpusPage): List<Long> {
        val heavyWorkspace = newWorkspace()
        val holder = open(heavy.file, heavyWorkspace, measuring)
        val session = open(page.file, client = measuring)
        val mark = RenderMark(directoryOf(heavyWorkspace))
        val nanos = List(REPEATS) {
            val holding = scope.async { rendered(holder, heavy.page, CAP) }
            check(waitUntil(TIMEOUT_MILLIS) { mark.blamedFor(null) == Passage(heavy.page) }) { "${heavy.name} sans sa marque" }
            val (rendering, nanos) = timed { rendered(session, page.page, CAP) }
            val held = runBlocking { holding.await() }
            check(rendering is Rendering.Rendered) { "${page.name} p. ${page.page} sous concurrence : $rendering" }
            check(held is Rendering.Rendered) { "${heavy.name} p. ${heavy.page} sous concurrence : $held" }
            nanos
        }
        closed(holder)
        closed(session)
        return nanos
    }

    /**
     * [heavy] rendue au plafond, [REPEATS] fois, chaque fois pendant que le document [name] s'ouvre dans une autre
     * session : l'appel part une fois la marque de l'ouverture posée, le verrou tenu ; une ouverture trop brève pour
     * qu'on voie sa marque est notée. Puis l'ouverture de [name] faite [REPEATS] fois ici par PdfRenderer, sa première
     * page comprise, comme `:pdf` la fait sous la marque.
     */
    private fun behindTheOpening(name: String, heavy: CorpusPage): BehindOpening {
        val session = open(heavy.file, client = measuring)
        val waits = List(REPEATS) {
            val workspace = newWorkspace()
            val mark = RenderMark(directoryOf(workspace))
            val opening = scope.async { openOutcome(opener(Corpus.file(name)), workspace, measuring) }
            val held = markedBefore(mark, RenderMark.OPENING) { opening.isCompleted }
            val (rendering, nanos) = timed { rendered(session, heavy.page, CAP) }
            val opened = awaited(opening)
            check(rendering is Rendering.Rendered) { "${heavy.name} p. ${heavy.page} derrière l'ouverture : $rendering" }
            check(opened is Outcome.Done) { "$name ouvert sous concurrence : $opened" }
            closed(opened.value)
            nanos to held
        }
        closed(session)
        val native = List(REPEATS) { timed { rendererOf(Corpus.file(name)).use { it.openPage(0).close() } }.second }
        return BehindOpening(name, heavy, waits.map { it.first }, waits.map { it.second }, native)
    }

    /**
     * Si [mark] nomme [passage] avant que [over] soit vrai, sondée à chaque milliseconde : une ouverture brève passerait
     * entre deux sondages de [waitUntil].
     */
    private fun markedBefore(mark: RenderMark, passage: Passage, over: () -> Boolean): Boolean {
        while (!over()) {
            if (mark.blamedFor(null) == passage) return true
            Thread.sleep(1)
        }
        return false
    }

    /** Le rendu de [page] par [session], sans autre délai que l'échéance du client ; son image recyclée. */
    private fun rendered(session: Session, page: Int, frame: PageFrame): Rendering =
        runBlocking { session.render(page, frame) }.also { (it as? Rendering.Rendered)?.image?.recycle() }

    private fun closed(session: Session) {
        session.close()
        ended(session)
    }

    /** Ce que rend [block], et sa durée en nanosecondes. */
    private inline fun <T> timed(block: () -> T): Pair<T, Long> {
        val start = SystemClock.elapsedRealtimeNanos()
        val result = block()
        return result to SystemClock.elapsedRealtimeNanos() - start
    }

    private fun issueOf(rendering: Rendering): String = rendering::class.java.simpleName

    /** La page [page] du document [name] du corpus. */
    private data class CorpusPage(val name: String, val page: Int) {
        val file: File get() = Corpus.file(name)

        fun json(): JSONObject = JSONObject().put("document", name).put("page", page)
    }

    /** Un rendu d'un classement : sa durée, et ce qu'il a rendu. */
    private class RankedPage(val page: CorpusPage, val nanos: Long, val issue: String) {
        fun json(): JSONObject = page.json().put("nanos", nanos).put("issue", issue)
    }

    /** Un document du classement : l'issue de son ouverture et sa durée, vue de l'appli, et ses pages rendues. */
    private class RankedDocument(val name: String, val outcome: String, val openingNanos: Long, val pages: List<RankedPage>) {
        fun json(): JSONObject = JSONObject().put("document", name).put("outcome", outcome)
            .put("opening_nanos", openingNanos).put("pages", JSONArray(pages.map(RankedPage::json)))
    }

    /**
     * Une page mesurée au plafond, en [pixels] pixels : ses appels seuls, ses rendus natifs, ce que ses appels ont
     * rendu, ses appels sous concurrence.
     */
    private data class CappedPage(
        val page: CorpusPage,
        val pixels: Long,
        val calls: List<Long>,
        val native: List<Long>,
        val issues: List<String>,
        val concurrent: List<Long> = emptyList(),
    ) {
        fun json(): JSONObject = page.json()
            .put("pixels", pixels)
            .put("alone_nanos", JSONArray(calls))
            .put("native_nanos", JSONArray(native))
            .put("concurrent_nanos", JSONArray(concurrent))
            .put("issues", JSONArray(issues))
    }

    /**
     * Les appels de [page] derrière l'ouverture du document [document] ([calls]), si sa marque a été vue avant chacun
     * ([held]), et cette ouverture faite seule par PdfRenderer ([native]).
     */
    private class BehindOpening(
        val document: String,
        val page: CorpusPage,
        val calls: List<Long>,
        val held: List<Boolean>,
        val native: List<Long>,
    ) {
        fun json(): JSONObject = page.json()
            .put("opening_document", document)
            .put("behind_nanos", JSONArray(calls))
            .put("held", JSONArray(held))
            .put("native_opening_nanos", JSONArray(native))
    }

    private companion object {
        const val EXPORT = "rendus"
        const val RANKING = "classement.json"
        const val CAPPED_RANKING = "candidats.json"
        const val FICHES = "rendus.json"
        const val OPENING = "ouverture.json"
        const val CANDIDATES = 10
        const val SLOWEST = 5
        const val REPEATS = 3
        const val DONE = "Done"
        const val RENDERED = "Rendered"

        /** Dix minutes : bien au-delà de tout rendu mesuré. */
        const val PATIENT_MILLIS = 600_000L

        /** Une colonne assez large pour que toute page, même seize fois plus large que haute, dépasse chaque plafond. */
        const val WIDE = 1 shl 16

        /** Le cadre du classement : un million de pixels. */
        val RANK = PageFrame(WIDE, maxPixels = 1_000_000L)

        /** Le cadre des mesures : le plafond de pixels. */
        val CAP = PageFrame(WIDE, maxPixels = PageFit.MAX_PIXELS)
    }
}
