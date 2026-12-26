package com.pdftech.pdf_tech.engine.service

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageOverlay
import com.pdftech.pdf_tech.engine.contract.PageText
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.SearchEvent
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.objects
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.text.visibleCharacters
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * La matrice des sessions (D-062, partie E, point 1) : chaque fichier de chaque part du corpus, dans le `:pdf` de production, une
 * session qui fait tout ce que fera la visionneuse. Elle s'ouvre et s'analyse, rend chaque page, en prépare les annotations et
 * la rend de nouveau, en lit le texte, y cherche un mot, puis se ferme. Ce qu'on y attend vient des oracles du PC
 * ([AnalysisOracle], `texte.json`), jamais du moteur. À la fin de toutes : le même `:pdf`, qui ne tient plus un fichier, et rien de
 * laissé dans les dossiers de l'appli.
 */
internal class SessionCorpusTest : SessionHarness(EngineService::class.java) {
    private val analysis = Tools.ofThisProcess().sessionLimits.analysis

    /** Les caractères visibles de chaque page, par fichier versionné que PdfBox lit : ceux de PDFium. */
    private val texts: Map<String, List<String>> by lazy {
        val files = Corpus.oracle("texte.json").getJSONObject("files")
        files.keys().asSequence().associateWith { name -> files.getJSONArray(name).objects().map { it.getString("text") } }
    }

    @Test
    fun eachVersionedFileServesTheWholeViewer() = assertServed(CorpusPart.VERSIONED)

    @Test
    fun eachRealFileServesTheWholeViewer() {
        CorpusPart.REAL.assumeOnTheDevice()
        assertServed(CorpusPart.REAL)
    }

    private fun assertServed(part: CorpusPart) {
        val served = AnalysisOracle.files.filterKeys(part::holdsFile)
            .mapNotNull { (name, facts) -> facts.expectedUnder(analysis)?.let { Expected(name, facts, it) } }
        // Un oracle appauvri passerait à vide : la part a des documents analysés, et des pages annotées.
        assertThat(served.count { it.isAnalysed }).isAtLeast(ANALYSED_AT_LEAST)
        assertThat(served.flatMap { it.facts.annotatedPages(drawsFields = false) }).isNotEmpty()
        served.forEach { it.file }
        val first = served.first()
        assertWithMessage(first.name).that(problemsOf(first)).isEmpty()
        val engine = checkNotNull(pidOf(PDF))
        val before = filesOfTheApp()

        val problems = served.drop(1).flatMap { file -> problemsOf(file).map { "${file.name} : $it" } }

        assertWithMessage(problems.take(SHOWN).joinToString("\n")).that(problems).isEmpty()
        assertThat(pidOf(PDF)).isEqualTo(engine)
        assertThat(filesOfTheApp().changedSince(before)).isEmpty()
        val roots = (served.map { it.file } + WorkspaceRef.rootIn(context)).toTypedArray()
        assertThat(OpenFiles.under(*roots, pid = engine)).isEmpty()
    }

    /** Les dossiers de l'appli, hors des espaces des sessions, que chacune juge à sa fin. */
    private fun filesOfTheApp() = AppFiles.beside(context, WorkspaceRef.rootIn(context))

    /** Ce qui sépare de [expected] une session du fichier, de son ouverture à sa fin. */
    private fun problemsOf(expected: Expected): List<String> {
        val workspace = newWorkspace()
        val millis = timeoutFor(expected.file)
        val opening = tracked(millis) { sessions.open(InputRef(0), null, workspace, analysis = true, opener(expected.file)) }
        val session = (opening as? Outcome.Done)?.value ?: return listOf("non ouverte : $opening")
        val problems = mutableListOf<String>()
        val state = analysed(session)
        if (state != expected.state) problems += "$state, attendu ${expected.state}"
        if (expected.isAnalysed && session.pages != expected.facts.pages.toInt()) problems += "${session.pages} pages"
        val pages = (0 until session.pages).shuffled(Random(SEED)).take(PAGES).sorted()
        pages.forEach { page -> problems += Visit(session, expected, page).problems().map { "page ${page + 1} : $it" } }
        session.close()
        if (ended(session) != SessionState.Ended(null)) problems += "finie par ${session.state.value}"
        problems += directoryOf(workspace).walk().filter { it.isFile && it.name != RENDER_MARK }.map { "laissé : ${it.name}" }
        return problems
    }

    /** Un fichier du corpus qu'une session montre, ce que l'oracle en dit, et l'issue attendue de son analyse sur cet appareil. */
    private class Expected(val name: String, val facts: AnalysisFacts, val state: SessionState) {
        val file: File by lazy { Corpus.file(name) }
        val isAnalysed get() = state == SessionState.Analysed
    }

    /** La page [page] de [session], regardée comme la visionneuse la montre. */
    private inner class Visit(private val session: Session, private val expected: Expected, private val page: Int) {
        private val hasOverlay = page in expected.facts.annotatedPages(PdfRendererOpener.drawsFields)

        fun problems(): List<String> = (annotations() + words()).toList()

        /** La page rendue, ses annotations préparées, puis la page rendue de nouveau. */
        private fun annotations(): Sequence<String> = sequence {
            val bare = render(session, page, FRAME) as? Rendering.Rendered ?: return@sequence yield("ne se rend pas")
            val overlay = within { session.overlay(page) }
            val (outcome, annotations) = when {
                !expected.isAnalysed -> PageOverlay.Unavailable to Annotations.NOT_SHOWN
                hasOverlay -> PageOverlay.Ready to Annotations.SHOWN
                else -> PageOverlay.Nothing to Annotations.NONE
            }
            if (overlay != outcome) yield("annotations : $overlay, attendu $outcome")
            val whole = render(session, page, FRAME) as? Rendering.Rendered ?: return@sequence yield("ne se rend plus")
            if (whole.annotations != annotations) yield("rendue ${whole.annotations}, attendu $annotations")
            if (whole.image.sameAs(bare.image) == (outcome == PageOverlay.Ready)) yield("image inattendue sous $outcome")
            bare.image.recycle()
            whole.image.recycle()
        }

        /** Son texte, celui que PDFium voit, et un de ses mots, que la recherche y trouve. L'ordre se juge ailleurs. */
        private fun words(): Sequence<String> = sequence {
            val text = within { session.text(page) }
            if (!expected.isAnalysed) {
                if (text != PageText.Unavailable) yield("un texte sans analyse : $text")
                return@sequence
            }
            val read = text as? PageText.Read ?: return@sequence yield("texte : $text")
            if (!read.isComplete) yield("texte incomplet")
            texts[expected.name]?.get(page)?.let { seen ->
                val ours = read.words.flatMap { visibleCharacters(it.text) }.sorted()
                if (ours != visibleCharacters(seen).sorted()) yield("${ours.size} caractères, PDFium en voit ${seen.length}")
            }
            val word = read.words.firstOrNull { it.text.length >= SEARCHED && it.text.all(Char::isLetter) } ?: return@sequence
            val found = within { session.search(word.text, page).first() }
            if ((found as? SearchEvent.PageSearched)?.takeIf { it.page == page }?.matches.isNullOrEmpty()) {
                yield("« ${word.text} » introuvable : $found")
            }
        }

        private fun <T> within(demand: suspend () -> T): T =
            runBlocking { withTimeout(timeoutFor(expected.file)) { demand() } }
    }

    private companion object {
        /** Les pages d'un long document regardées, tirées au sort de [SEED]. */
        const val PAGES = 50
        const val SEED = 20_261_226
        const val ANALYSED_AT_LEAST = 5

        /** Un mot d'au moins autant de lettres se cherche. */
        const val SEARCHED = 4
        const val SHOWN = 20

        /** Le fichier de la marque d'un rendu, le seul qu'une session laisse dans son espace, que l'appli efface. */
        const val RENDER_MARK = "rendering"
    }
}
