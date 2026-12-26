package com.pdftech.pdf_tech.engine.pages

import android.graphics.Color
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * La boîte que lit [DisplayedBox] est celle que PdfRenderer affiche (D-062, D.4, point 7) : sa taille, et sa place, que dit
 * un carré noir peint en bas à gauche de la boîte attendue. Une boîte de la bonne taille au mauvais endroit poserait les
 * annotations de travers.
 */
class DisplayedBoxOracleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.noBackupFilesDir, "boite-affichee.pdf")

    @Before
    fun setUp() = PdfBoxSetup.init(context)

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun theBoxReadIsTheOnePdfRendererDisplays() {
        CASES.forEach { case ->
            case.write(file)
            val read = PDDocument.load(file).use { document ->
                DisplayedBox(document.document).of(PageTree.of(document.documentCatalog.cosObject) {}.slots.single())
            }

            assertWithMessage("${case.name} : lue").that(read?.let(::sidesOf)).isEqualTo(sidesOf(case.expected))
            assertShown(case)
        }
    }

    /** Hors de sa `/MediaBox`, une `/CropBox` ne laisse rien à montrer. */
    @Test
    fun aCropBoxOutsideItsPageLeavesNothing() {
        Case("dehors", "/MediaBox [0 0 100 200] /CropBox [300 300 400 400]", PDRectangle()).write(file)

        PDDocument.load(file).use { document ->
            val page = PageTree.of(document.documentCatalog.cosObject) {}.slots.single()
            assertWithMessage("lue").that(DisplayedBox(document.document).of(page)).isNull()
        }
    }

    /** PdfRenderer affiche la page de [case] à la taille de sa boîte, le carré dans son coin et pas plus loin. */
    private fun assertShown(case: Case) {
        val opening = PdfRendererOpener.open(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), password = null)
        (opening as RasterOpening.Opened).document.use { document ->
            assertWithMessage("${case.name} : taille").that(opening.firstPage)
                .isEqualTo(PageSize(case.expected.width, case.expected.height))
            val image = checkNotNull(document.render(0, PageFrame(case.expected.width.toInt(), maxPixels = Long.MAX_VALUE))).image
            val dark = { inside: Int -> Color.red(image.getPixel(inside, image.height - inside)) < DARK }
            assertWithMessage("${case.name} : coin").that(dark(MARK / 2)).isTrue()
            assertWithMessage("${case.name} : au-delà du coin").that(dark(MARK * 2)).isFalse()
            image.recycle()
        }
    }

    private fun sidesOf(box: PDRectangle) = listOf(box.lowerLeftX, box.lowerLeftY, box.upperRightX, box.upperRightY)

    /** Un fichier d'une page d'entrées [page], sous une racine d'entrées [root] ; [expected], la boîte affichée. */
    private class Case(val name: String, val page: String, val expected: PDRectangle, val root: String = "") {
        fun write(file: File) {
            val mark = "0 g ${expected.lowerLeftX} ${expected.lowerLeftY} $MARK $MARK re f"
            HandWrittenPdf()
                .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
                .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 $root >>")
                .put(3, "<< /Type /Page /Parent 2 0 R /Contents 4 0 R $page >>")
                .put(4, "<< /Length ${mark.length} >>\nstream\n$mark\nendstream")
                .put(5, "150")
                .write(file)
        }
    }

    private companion object {
        const val MARK = 20
        const val DARK = 128

        val LETTER = box(0, 0, 612, 792)

        /** Sa largeur, recalculée de celle qu'on lui donnerait, ne serait plus la même en `Float`. */
        val ROUNDED = PDRectangle().apply {
            lowerLeftX = 54.642f
            upperRightX = 666.642f
            upperRightY = 200f
        }

        fun box(left: Int, bottom: Int, right: Int, top: Int) =
            PDRectangle(left.toFloat(), bottom.toFloat(), (right - left).toFloat(), (top - bottom).toFloat())

        val CASES = listOf(
            Case("simple", "/MediaBox [0 0 100 200]", box(0, 0, 100, 200)),
            Case("décalée", "/MediaBox [-50 30 100 200]", box(-50, 30, 100, 200)),
            Case("coins échangés", "/MediaBox [100 200 0 0]", box(0, 0, 100, 200)),
            Case("référence", "/MediaBox [0 0 5 0 R 200]", box(0, 0, 150, 200)),
            Case("sans", "", LETTER),
            Case("plate", "/MediaBox [0 0 100 0]", LETTER),
            Case("trois nombres", "/MediaBox [100 200 0]", LETTER),
            Case("héritée", "", box(0, 0, 100, 200), root = "/MediaBox [0 0 100 200]"),
            Case("coupée", "/MediaBox [0 0 300 300] /CropBox [40 60 140 260]", box(40, 60, 140, 260)),
            Case("coupée, à un arrondi près", "/MediaBox [0 0 700 300] /CropBox [54.642 0 666.642 200]", ROUNDED),
            Case("qui déborde", "/MediaBox [0 0 300 300] /CropBox [100 100 400 400]", box(100, 100, 300, 300)),
            Case("coupe plate", "/MediaBox [0 0 100 200] /CropBox [10 10 10 90]", box(0, 0, 100, 200)),
            Case("coupe héritée", "/MediaBox [0 0 300 300]", box(40, 60, 140, 260), root = "/CropBox [40 60 140 260]"),
        )
    }
}
