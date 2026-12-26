package com.pdftech.pdf_tech.engine.overlay

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption
import com.pdftech.pdf_tech.engine.document.FileFacts
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.service.CorpusPart
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Le calque de chaque page du corpus, champs compris, construit sur l'appareil et exporté pour le juge du PC
 * ([OverlayExport]). Ici ne se prouve que ce que l'appareil est seul à pouvoir dire : chaque calque se construit et s'écrit,
 * et il y en a. Ce qu'il dessine se juge contre PDFium, par `tools/check_calque.py`.
 */
class OverlayCorpusTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "calque-corpus")

    @Before
    fun setUp() {
        PdfBoxSetup.init(context)
        folder.deleteRecursively()
        folder.mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun everyAnnotatedPageOfTheCorpusHasItsOverlay() {
        assertThat(exported(CorpusPart.VERSIONED, Corpus.facts)).isAtLeast(OVERLAYS_AT_LEAST)
    }

    /**
     * Une page d'un formulaire de l'administration américaine, une d'un journal officiel signé. L'autre page du formulaire n'a
     * que des cases sans état « Off » : rien à dessiner, comme le juge le confirme.
     */
    @Test
    fun everyAnnotatedPageOfTheRealCorpusHasItsOverlay() {
        CorpusPart.REAL.assumeOnTheDevice()
        assertThat(exported(CorpusPart.REAL, Corpus.realFacts)).isEqualTo(REAL_OVERLAYS)
    }

    /** Exporte chaque page de [files], avec ou sans calque ; rend le nombre de calques. */
    private fun exported(part: CorpusPart, files: Map<String, FileFacts>): Int {
        val export = OverlayExport(context, part.export("juge-calque"))
        val built = files.filterValues(::isRead).entries.sumOf { (name, facts) ->
            TestOpenings.opened(Corpus.file(name), folder, facts.encryption?.user?.ifEmpty { null }).use { opened ->
                val builder = OverlayBuilder(opened.document, withFields = true, maxAnnotations = Int.MAX_VALUE)
                PageTree.of(opened.document.documentCatalog.cosObject) {}.slots.withIndex().count { (index, page) ->
                    val overlay = builder.build(page) {}
                    export.corpusPage(name, index, overlay)
                    overlay is Overlay.Built
                }
            }
        }
        export.write()
        return built
    }

    /** Un fichier abîmé, ou chiffré pour un certificat, n'a pas de page à comparer. */
    private fun isRead(facts: FileFacts): Boolean =
        !facts.damaged && (facts.encryption?.filter ?: ExpectedEncryption.STANDARD) == ExpectedEncryption.STANDARD

    private companion object {
        /** Les calques du corpus versionné à l'écriture du test : il ne doit que grandir. */
        const val OVERLAYS_AT_LEAST = 30
        const val REAL_OVERLAYS = 2
    }
}
