package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Ce que PdfBox perd à l'ouverture, et que l'écriture perdrait en silence, est refusé (D-060, décision 1), sous
 * Android : sous la JVM, le journal de PdfBox lève, et l'échec qu'il avale deviendrait un refus pour une autre raison.
 * Les fichiers sont écrits octet par octet ([HandWrittenPdf]) ; chaque refus a son témoin qui s'ouvre.
 */
class PdfBoxLossTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "pdfbox-loss")
    private val memory = PdfMemory(File(folder, "scratch"), Long.MAX_VALUE, TestLimits.NO_WORKING_CEILING)

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        folder.deleteRecursively()
        File(folder, "scratch").mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /**
     * Les ressources d'une page tiennent dans un flux d'objets compressé deux fois, `/Filter [/FlateDecode
     * /FlateDecode]`. PDFium le décode ; PdfBox le refuse (`COSInputStream.create`, « Duplicate »), avale l'échec, et
     * ses membres restent nuls. Compressé une fois, le même fichier s'ouvre.
     */
    @Test
    fun aPageWhoseResourcesPdfBoxCouldNotDecodeIsUnreadable() {
        assertThat(refusal(pageWithResourcesInStream(flatePasses = 2))).isEqualTo(Refusal.Unreadable)
        assertThat(pagesOf(pageWithResourcesInStream(flatePasses = 1))).isEqualTo(1)
    }

    /**
     * Un membre que rien n'atteint désigne un objet d'un flux que PdfBox ne décoderait pas, et qu'il n'a donc jamais
     * lu : sa cible reste nulle, sans aucune perte. Le contrôle ne parcourt que ce que le document atteint.
     */
    @Test
    fun anUnreadObjectThatOnlyAnOrphanDesignatesLosesNothing() {
        val file = HandWrittenPdf()
            .put(1, CATALOG)
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, page("/Resources 5 0 R"))
            .putStream(4, mapOf(5 to RESOURCES, 6 to "<< /Vers 8 0 R >>"))
            .putStream(7, mapOf(8 to "<< /Perdu true >>"), flatePasses = 2)
            .write(file("orphelin.pdf"))

        assertThat(pagesOf(file)).isEqualTo(1)
    }

    /** Un objet vide (`5 0 obj endobj`) est nul pour PdfBox comme pour PDFium : l'écrire `null` ne perd rien. */
    @Test
    fun anEmptyObjectIsNullForEveryReaderAndOpens() {
        val file = HandWrittenPdf()
            .put(1, CATALOG)
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, page("/Resources 4 0 R"))
            .put(4, "")
            .write(file("vide.pdf"))

        assertThat(pagesOf(file)).isEqualTo(1)
    }

    /**
     * Une référence à une génération que la table ne déclare pas pour son numéro : PDFium lit l'objet par son numéro
     * (PdfRenderer affiche le 270 de `5 0`, sous Android 8 comme 14), PdfBox n'y trouve rien, et lirait 180 du nœud
     * parent (D-061, E4, D11). Le témoin : la même référence à la bonne génération.
     */
    @Test
    fun aReferenceToAnotherGenerationOfAnObjectIsUnreadable() {
        assertThat(refusal(rotatedBy("5 1 R"))).isEqualTo(Refusal.Unreadable)
        assertThat(pagesOf(rotatedBy("5 0 R"))).isEqualTo(1)
    }

    private fun rotatedBy(reference: String): File = HandWrittenPdf()
        .put(1, CATALOG)
        .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 /Rotate 180 >>")
        .put(3, page("/Rotate $reference"))
        .put(5, "270")
        .write(file("rotation-${reference.replace(' ', '-')}.pdf"))

    /**
     * Sans table des références, PdfBox reconstruit le trailer, puis retire des `/Kids` une page écrite en ligne
     * (`checkPages`) : la réécriture complète, seul mode d'un fichier réparé, la perdrait. Les témoins : la même page
     * en objet, un enfant que la table ne déclare pas (nul, il n'est pas une page), et la page en ligne dans un fichier
     * que PdfBox ne répare pas, où elle compte.
     */
    @Test
    fun aRepairThatDropsAPageWrittenInLineIsUnreadable() {
        val inLine = page("")
        assertThat(refusal(twoPages(kids = "[3 0 R $inLine]", table = false))).isEqualTo(Refusal.Unreadable)

        assertThat(pagesOf(twoPages(kids = "[3 0 R 4 0 R]", table = false))).isEqualTo(2)
        assertThat(pagesOf(twoPages(kids = "[3 0 R 9 0 R]", table = false))).isEqualTo(1)
        assertThat(pagesOf(twoPages(kids = "[3 0 R $inLine]", table = true))).isEqualTo(2)
    }

    private fun pageWithResourcesInStream(flatePasses: Int): File = HandWrittenPdf()
        .put(1, CATALOG)
        .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        .put(3, page("/Resources 5 0 R"))
        .putStream(4, mapOf(5 to RESOURCES), flatePasses)
        .write(file("ressources-$flatePasses.pdf"))

    /** Le nœud racine aux enfants [kids], et deux pages en objets, 3 et 4. */
    private fun twoPages(kids: String, table: Boolean): File = HandWrittenPdf()
        .put(1, CATALOG)
        .put(2, "<< /Type /Pages /Kids $kids /Count 2 >>")
        .put(3, page(""))
        .put(4, page(""))
        .write(file("deux-pages-${kids.hashCode()}-$table.pdf"), if (table) Table.STREAM else Table.NONE)

    private fun page(entries: String) = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] $entries >>"

    private fun file(name: String) = File(folder, name)

    private fun opening(file: File): Opening =
        DocumentOpener.open(RandomAccessFile(file, "r").channel, null, memory) {}

    /** Le motif du refus de [file] ; un document ouvert fait échouer le test. */
    private fun refusal(file: File): Refusal {
        val opening = opening(file)
        if (opening is Opening.Opened) opening.document.close()
        assertWithMessage(file.name).that(opening).isInstanceOf(Opening.Refused::class.java)
        return (opening as Opening.Refused).reason
    }

    /** Les pages de [file], qui doit s'ouvrir. */
    private fun pagesOf(file: File): Int {
        val opening = opening(file)
        assertWithMessage(file.name).that(opening).isInstanceOf(Opening.Opened::class.java)
        return (opening as Opening.Opened).document.use { it.facts.pages }
    }

    private companion object {
        const val CATALOG = "<< /Type /Catalog /Pages 2 0 R >>"
        const val RESOURCES = "<< /ProcSet [/PDF] >>"
    }
}
