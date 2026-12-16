package com.pdftech.pdf_tech.engine.pages

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.job.RecordingScope
import com.pdftech.pdf_tech.engine.write.IncrementalWriter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.RandomAccessBufferedFileInputStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * L'oracle de Pivoter, PdfRenderer (D-060, décision 6) : ce que lit [DisplayedRotation] doit être ce qu'il affiche, et
 * une page tournée par [Rotate] doit s'y afficher tournée de la valeur demandée.
 *
 * Chaque cas est une page de 200 × 300 points, marquée d'un carré noir en haut à gauche ; le coin où PdfRenderer le
 * dessine dit la rotation qu'il affiche (un quart de tour, dans le sens des aiguilles d'une montre, le porte en haut à
 * droite). Les fichiers sont écrits octet par octet ([HandWrittenPdf]) : PdfBox ne sait pas écrire un `/Rotate 100`
 * ni un `/Rotate null`.
 */
class RotationOracleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "rotation-oracle")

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
    fun theRotationReadIsTheOnePdfRendererDisplays() {
        CASES.forEach { case ->
            val file = case.write(folder)
            val read = PDDocument.load(file).use { document ->
                DisplayedRotation(document.document).of(PageTree.of(document.documentCatalog.cosObject) {}.slots.single())
            }

            assertWithMessage("${case.name} : affichée").that(displayed(file)).isEqualTo(case.expected)
            assertWithMessage("${case.name} : lue").that(read).isEqualTo(case.expected)
        }
    }

    @Test
    fun eachPageTurnsOnScreenByTheRotationRequested() {
        CASES.forEach { case ->
            val input = case.write(folder)
            val before = displayed(input)
            Rotation.entries.forEach { rotation ->
                val output = turned(input, rotation, "${case.name}-${rotation.degrees}.pdf")

                assertWithMessage("${case.name}, tournée de ${rotation.degrees}").that(displayed(output))
                    .isEqualTo((before + rotation.degrees) % FULL_TURN)
            }
        }
    }

    /** Une racine sans `/Kids` est elle-même la page que PdfRenderer affiche : Pivoter la tourne (D-061, E4, D9). */
    @Test
    fun aRootThatIsItsOwnPageTurnsOnScreen() {
        val input = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Count 1 /MediaBox [0 0 200 300] /Contents 4 0 R >>")
            .put(4, "<< /Length ${MARK.length} >>\nstream\n$MARK\nendstream")
            .write(File(folder, "racine-page.pdf"))
        assertWithMessage("racine : affichée").that(displayed(input)).isEqualTo(0)

        Rotation.entries.forEach { rotation ->
            val output = turned(input, rotation, "racine-page-${rotation.degrees}.pdf")

            assertWithMessage("racine, tournée de ${rotation.degrees}").that(displayed(output)).isEqualTo(rotation.degrees)
        }
    }

    /**
     * Un quart de tour ajouté par une révision ([IncrementalWriter], le mode d'un document signé) s'affiche tourné,
     * sauf là où PdfRenderer ne voit pas la révision d'une page compressée d'un fichier hybride ([HiddenRevisions],
     * D-061, E4) : il l'affiche alors comme avant. La page est en clair ou dans un flux d'objets, sous une table en flux
     * ou hybride : seule la page compressée d'un fichier hybride est dite cachée, et elle ne s'affiche comme avant que
     * sur les versions d'Android qui ont le défaut.
     */
    @Test
    fun aRotationAddedByARevisionTurnsOnScreenWhereverPdfRendererReadsTheRevision() {
        for (table in listOf(Table.HYBRID, Table.STREAM)) {
            for (compressed in listOf(false, true)) {
                val name = "$table-${if (compressed) "compressee" else "en-clair"}"
                val page = "<< /Type /Page $PARENT /MediaBox [0 0 200 300] /Contents 4 0 R >>"
                val pdf = HandWrittenPdf()
                    .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
                    .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                    .put(4, "<< /Length ${MARK.length} >>\nstream\n$MARK\nendstream")
                val input = (if (compressed) pdf.putStream(5, mapOf(3 to page)) else pdf.put(3, page))
                    .write(File(folder, "$name.pdf"), table)
                val hidden = HiddenRevisions.pagesOf(input)
                assertWithMessage("$name : affichée").that(displayed(input)).isEqualTo(0)
                assertWithMessage("$name : pages cachées").that(hidden)
                    .isEqualTo(if (table == Table.HYBRID && compressed) setOf(0) else emptySet())

                val expected = if (hidden.isNotEmpty() && HiddenRevisions.onThisDevice) 0 else Rotation.QUARTER.degrees
                assertWithMessage("$name, révisée").that(displayed(revised(input, "$name-revision.pdf")))
                    .isEqualTo(expected)
            }
        }
    }

    /** [input] tourné d'un quart de tour par Pivoter, puis enregistré sous [name] par une révision. */
    private fun revised(input: File, name: String): File = File(folder, name).also { output ->
        PDDocument.load(input).use { document ->
            Rotate(Rotation.QUARTER).modify(document, RecordingScope())
            val pages = document.pages.mapTo(HashSet()) { it.cosObject }
            RandomAccessBufferedFileInputStream(input).use { source ->
                output.outputStream().use { IncrementalWriter.write(document, source, pages, it) {} }
            }
        }
    }

    /** [input] tourné de [rotation] par Pivoter, enregistré sous [name]. */
    private fun turned(input: File, rotation: Rotation, name: String): File = File(folder, name).also { output ->
        PDDocument.load(input).use { document ->
            Rotate(rotation).modify(document, RecordingScope())
            document.save(output)
        }
    }

    /** La rotation que PdfRenderer affiche pour la première page de [file] : le coin où il dessine la marque. */
    private fun displayed(file: File): Int = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        .use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    markedCorner(bitmap).also { bitmap.recycle() }
                }
            }
        }

    /** Le coin noir de [bitmap], en degrés : 0 en haut à gauche, puis dans le sens des aiguilles d'une montre. */
    private fun markedCorner(bitmap: Bitmap): Int {
        val right = bitmap.width - INSIDE
        val bottom = bitmap.height - INSIDE
        val corners = mapOf(0 to (INSIDE to INSIDE), 90 to (right to INSIDE), 180 to (right to bottom), 270 to (INSIDE to bottom))
        val dark = corners.filterValues { (x, y) -> Color.red(bitmap.getPixel(x, y)) < DARK }.keys
        check(dark.size == 1) { "un seul coin marqué, pas ${dark.size}" }
        return dark.single()
    }

    /**
     * Un fichier d'une page : [page] ses entrées (avec son `/Parent`), [root] celles du nœud racine, [extra] des objets
     * de plus, à partir de 5 ; [expected] la rotation que PdfRenderer affiche.
     */
    private class Case(
        val name: String,
        val page: String,
        val expected: Int,
        val root: String = "",
        val extra: Map<Int, String> = emptyMap(),
    ) {
        fun write(folder: File): File = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 $root >>")
            .put(3, "<< /Type /Page /MediaBox [0 0 200 300] /Contents 4 0 R $page >>")
            .put(4, "<< /Length ${MARK.length} >>\nstream\n$MARK\nendstream")
            .apply { extra.forEach { (number, body) -> put(number, body) } }
            .write(File(folder, "$name.pdf"))
    }

    private companion object {
        const val FULL_TURN = 360

        /** Un pixel pris à dix points du bord, dans le carré de cinquante. */
        const val INSIDE = 10
        const val DARK = 128

        /** Un carré noir de 50 points, en haut à gauche de la page de 200 × 300. */
        const val MARK = "0 g 0 250 50 50 re f"
        const val PARENT = "/Parent 2 0 R"

        val CASES = listOf(
            Case("sans", PARENT, 0),
            Case("90", "$PARENT /Rotate 90", 90),
            Case("180", "$PARENT /Rotate 180", 180),
            Case("270", "$PARENT /Rotate 270", 270),
            Case("moins-90", "$PARENT /Rotate -90", 270),
            Case("450", "$PARENT /Rotate 450", 90),
            // Pas un multiple de 90 : divisé vers zéro, là où PdfBox compte 0.
            Case("100", "$PARENT /Rotate 100", 90),
            Case("moins-100", "$PARENT /Rotate -100", 270),
            Case("89", "$PARENT /Rotate 89", 0),
            Case("reel", "$PARENT /Rotate 90.9", 90),
            Case("reel-negatif", "$PARENT /Rotate -90.5", 270),
            // La remontée de /Parent, et ce qui l'arrête.
            Case("herite", PARENT, 90, root = "/Rotate 90"),
            Case("nom", "$PARENT /Rotate /R90", 0, root = "/Rotate 90"),
            Case("chaine", "$PARENT /Rotate (90)", 0, root = "/Rotate 90"),
            Case("null", "$PARENT /Rotate null", 0, root = "/Rotate 180"),
            Case("reference-vers-rien", "$PARENT /Rotate 9 0 R", 180, root = "/Rotate 180"),
            Case("objet-null", "$PARENT /Rotate 5 0 R", 0, root = "/Rotate 180", extra = mapOf(5 to "null")),
            Case("objet-vide", "$PARENT /Rotate 5 0 R", 180, root = "/Rotate 180", extra = mapOf(5 to "")),
            Case("objet-nombre", "$PARENT /Rotate 5 0 R", 270, extra = mapOf(5 to "270")),
            Case("parent-hors-arbre", "/Parent 5 0 R", 90, root = "/Rotate 180", extra = mapOf(5 to "<< /Rotate 90 >>")),
            Case("parents-en-boucle", "/Parent 5 0 R", 0, extra = mapOf(5 to "<< /Parent 6 0 R >>", 6 to "<< /Parent 5 0 R >>")),
        )
    }
}
