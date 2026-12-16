package com.pdftech.pdf_tech.engine.document

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * L'oracle de [PageTree], PdfRenderer (D-060, décision 5 ; D-061, E4, D9) : chaque page que PdfRenderer ouvre est une
 * page que lit le moteur, pour qu'un outil qui change toutes les pages n'en laisse aucune de côté. Les rangs, eux,
 * diffèrent quand l'arbre est faux, et d'une version d'Android à l'autre (voir [PageTree]) : le message les montre
 * tous, cas par cas. Chaque page d'un cas a sa largeur propre : la largeur d'une page ouverte dit laquelle c'est. Une
 * page que PdfRenderer compte sans pouvoir l'ouvrir n'existe pour personne.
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
        val seen = CASES.map { case ->
            val file = case.write(folder)
            Seen(case.name, displayed(file), read(file))
        }

        assertWithMessage(seen.joinToString("\n", "\n"))
            .that(seen.filterNot { it.read.containsAll(it.displayed.filterNotNull()) })
            .isEmpty()
    }

    /** Ce qu'un cas a donné : les largeurs des pages que PdfRenderer compte (nulle s'il ne l'ouvre pas), et lues. */
    private class Seen(val name: String, val displayed: List<Int?>, val read: List<Int>) {
        override fun toString() = "$name : PdfRenderer $displayed, moteur $read"
    }

    private fun displayed(file: File): List<Int?> = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        .use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                (0 until renderer.pageCount).map { index ->
                    try {
                        renderer.openPage(index).use { it.width }
                    } catch (expected: IllegalStateException) {
                        // « cannot load page » : compté, pas ouvert.
                        null
                    }
                }
            }
        }

    /** La largeur de chaque place de page, lue dans son propre `/MediaBox` : chaque page d'un cas porte le sien. */
    private fun read(file: File): List<Int> = PDDocument.load(file).use { document ->
        PageTree.of(document.documentCatalog.cosObject) {}.slots.map(::widthOf)
    }

    private fun widthOf(page: COSDictionary): Int {
        val box = page.getDictionaryObject(COSName.MEDIA_BOX) as COSArray
        return (box.getObject(2) as COSNumber).intValue() - (box.getObject(0) as COSNumber).intValue()
    }

    /**
     * Un fichier dont [root] est le nœud racine (objet 2) ; les pages 3, 5 et 6 ont 200, 220 et 240 de large, [node]
     * est l'objet 7, un nœud de 230 de large.
     */
    private class Case(val name: String, val root: String, val node: String = "null") {
        fun write(folder: File): File = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, root)
            .put(3, page(WIDTH_3))
            .put(5, page(WIDTH_5))
            .put(6, page(WIDTH_6))
            .put(7, node)
            .write(File(folder, "$name.pdf"))

        private fun page(width: Int) = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $width 300] >>"
    }

    private companion object {
        const val WIDTH_3 = 200
        const val WIDTH_5 = 220
        const val WIDTH_6 = 240

        /** La racine elle-même, quand elle est une page : 210 de large. */
        const val ROOT_BOX = "/MediaBox [0 0 210 300]"

        /** Le nœud 7, quand il est une page : 230 de large. */
        const val NODE_BOX = "/MediaBox [0 0 230 300]"

        val CASES = listOf(
            Case("sain", "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>"),
            // D9 : une racine sans /Kids.
            Case("racine-sans-kids", "<< /Type /Pages /Count 1 $ROOT_BOX >>"),
            Case("racine-sans-kids-ni-count", "<< /Type /Pages $ROOT_BOX >>"),
            Case("racine-kids-vide", "<< /Type /Pages /Kids [] /Count 0 $ROOT_BOX >>"),
            Case("racine-kids-pas-un-tableau", "<< /Type /Pages /Kids 3 0 R /Count 1 $ROOT_BOX >>"),
            Case("racine-kids-pas-un-tableau-sans-count", "<< /Type /Pages /Kids 3 0 R $ROOT_BOX >>"),
            // Un /Count qui ment.
            Case("count-trop-petit", "<< /Type /Pages /Kids [3 0 R 5 0 R 6 0 R] /Count 1 >>"),
            Case("count-trop-grand", "<< /Type /Pages /Kids [3 0 R] /Count 3 >>"),
            Case("count-absent", "<< /Type /Pages /Kids [3 0 R 5 0 R] >>"),
            Case("count-negatif", "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count -1 >>"),
            // Sous la racine : un enfant qui n'est pas un dictionnaire, ou dont /Kids n'est pas un tableau.
            Case("enfant-entier", "<< /Type /Pages /Kids [3 0 R 9 5 0 R] >>"),
            Case("enfant-entier-count", "<< /Type /Pages /Kids [3 0 R 9 5 0 R] /Count 2 >>"),
            Case("enfant-null", "<< /Type /Pages /Kids [3 0 R null 5 0 R] >>"),
            Case("enfant-reference-vers-rien", "<< /Type /Pages /Kids [3 0 R 12 0 R 5 0 R] >>"),
            Case("enfant-kids-entier", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Kids 8 $NODE_BOX >>"),
            Case("enfant-kids-entier-count", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Kids 8 /Count 1 $NODE_BOX >>"),
            Case("enfant-kids-entier-racine-count", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] /Count 3 >>", "<< /Kids 8 $NODE_BOX >>"),
            Case("enfant-kids-vide", "<< /Type /Pages /Kids [3 0 R 7 0 R 5 0 R] >>", "<< /Type /Pages /Kids [] $NODE_BOX >>"),
        )
    }
}
