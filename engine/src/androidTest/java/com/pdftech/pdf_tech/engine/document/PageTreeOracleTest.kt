package com.pdftech.pdf_tech.engine.document

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * L'oracle de [PageTree], PdfRenderer (D-060, décision 5 ; D-061, E4, D9) : chaque page que PdfRenderer ouvre est une
 * page que lit le moteur, pour qu'un outil qui change toutes les pages n'en laisse aucune de côté. Les rangs, eux,
 * diffèrent quand l'arbre est faux, et d'une version d'Android à l'autre (voir [PageTree]) : le message les montre
 * tous, cas par cas ; leur identité sur un arbre régulier est prouvée à part (`SessionRanksTest`). Les cas
 * ([PageTreeCases.drawn]) donnent à chaque page sa largeur propre : la largeur d'une page ouverte dit laquelle c'est.
 * Une page que PdfRenderer compte sans pouvoir la charger ([PageTreeCases.loaded]) n'existe pour personne.
 */
class PageTreeOracleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "page-tree-oracle")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        folder.deleteRecursively()
        folder.mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun everyPageRendererOpensIsOneTheEngineReads() {
        val seen = PageTreeCases.drawn.map { case ->
            val file = case.write(folder)
            Seen(case.name, PageTreeCases.displayedWidths(file), PageTreeCases.slotWidths(file))
        }

        assertWithMessage(seen.joinToString("\n", "\n"))
            .that(seen.filterNot { it.read.containsAll(it.displayed.filterNotNull()) })
            .isEmpty()
    }

    /**
     * Le fait de l'appareil qui fonde la règle du moteur (D-062, B.5.4.1) : une page que PdfRenderer charge n'a jamais
     * de taille nulle, même sous une `/MediaBox` vide ou plate (PDFium lui donne le format Letter). Une page de taille
     * nulle n'est donc qu'une page qu'il n'a pas. Si une mise à jour de PdfRenderer le changeait, ce test le dirait.
     */
    @Test
    fun aPageThatPdfRendererLoadsNeverHasAZeroSize() {
        for (box in listOf(PDRectangle(0f, 0f), PDRectangle(0f, FLAT_HEIGHT))) {
            val size = sizeOfOnlyPage(box)
            assertWithMessage("$box : $size").that(size.first > 0 && size.second > 0).isTrue()
        }
    }

    /** La taille que PdfRenderer donne à l'unique page d'un document sous [box], ouverte directement. */
    private fun sizeOfOnlyPage(box: PDRectangle): Pair<Int, Int> {
        val file = File(folder, "degeneree.pdf")
        PDDocument().use { document ->
            document.addPage(PDPage(box))
            document.save(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer -> renderer.openPage(0).use { it.width to it.height } }
        }
    }

    /** Ce qu'un cas a donné : les largeurs des pages que PdfRenderer compte (nulle s'il ne la charge pas), et lues. */
    private class Seen(val name: String, val displayed: List<Int?>, val read: List<Int>) {
        override fun toString() = "$name : PdfRenderer $displayed, moteur $read"
    }

    private companion object {
        const val FLAT_HEIGHT = 300f
    }
}
