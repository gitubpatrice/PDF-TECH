package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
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
 * Une page que PdfRenderer compte sans pouvoir l'ouvrir n'existe pour personne.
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

    /** Ce qu'un cas a donné : les largeurs des pages que PdfRenderer compte (nulle s'il ne l'ouvre pas), et lues. */
    private class Seen(val name: String, val displayed: List<Int?>, val read: List<Int>) {
        override fun toString() = "$name : PdfRenderer $displayed, moteur $read"
    }
}
