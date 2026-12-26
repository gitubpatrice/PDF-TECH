package com.pdftech.pdf_tech.engine.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.write.FullWriter
import com.pdftech.pdf_tech.engine.write.WrittenSize
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import java.io.File

/**
 * Le calque des annotations (D-062, D.4.1), jugé sur l'image : la page, puis son calque, rendus par PdfRenderer dans la même
 * image, comme le fera la session. Les champs n'y sont jamais : à partir d'Android 15, PdfRenderer les dessine lui-même.
 * Chaque document et son calque sont exportés ([OverlayExport]) : le juge du PC les compare à ce que PDFium fait seul.
 */
class OverlayBuilderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "calque")

    @get:Rule
    val test = TestName()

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

    /** Un surlignage en « produit », dans un groupe isolé ou non, jaunit le blanc et laisse le noir. */
    @Test
    fun aHighlightLeavesTheTextBlack() {
        listOf("", "/Group << /S /Transparency >>", "/Group << /S /Transparency /I true >>", "/Group 61 0 R").forEach { group ->
            val pdf = annotated("0 g 100 100 50 50 re f", "/Subtype /Highlight /Rect [100 100 200 150] /AP << /N 60 0 R >>")
                .put(60, form("/G gs 1 1 0 rg 0 0 100 50 re f", "/ExtGState << /G << /BM /Multiply >> >>", group))
                .put(61, "<< /S /Transparency /I true >>")

            shown(pdf) { image ->
                assertWithMessage("$group : noir").that(image.colorAt(125, 125)).isEqualTo(Color.BLACK)
                assertWithMessage("$group : blanc").that(image.colorAt(175, 125)).isEqualTo(Color.YELLOW)
                assertWithMessage("$group : à côté").that(image.colorAt(225, 125)).isEqualTo(Color.WHITE)
            }
        }
    }

    /** L'annotation tombe sur son rectangle, la page tournée des quatre quarts, ou en `/Rotate 100`, et coupée de travers. */
    @Test
    fun anAnnotationFallsOnItsRectangleWhateverTheGeometryOfThePage() {
        listOf(0, 90, 180, 270, 100).forEach { rotate ->
            // Le contenu peint en noir le rectangle de l'annotation : rouge, elle doit le couvrir entier, et rien d'autre.
            val pdf = annotated(
                "0 g 100 100 60 30 re f",
                "/Subtype /Square /Rect [100 100 160 130] /AP << /N 60 0 R >>",
                page = "/MediaBox [-20 10 400 500] /CropBox [50 70 300 450] /Rotate $rotate",
            ).put(60, form("1 0 0 rg 0 0 100 50 re f"))

            shown(pdf) { image ->
                val colors = image.pixels().groupingBy { it }.eachCount()
                assertWithMessage("$rotate : rouge").that(colors[Color.RED] ?: 0).isAtLeast(60 * 30)
                assertWithMessage("$rotate : noir").that(colors[Color.BLACK] ?: 0).isEqualTo(0)
            }
        }
    }

    /** Sans boîte lisible, la page et son calque ont le même format, Letter. */
    @Test
    fun aPageWithoutABoxGetsAnOverlayOfItsSize() {
        val pdf = annotated("", "/Subtype /Square /Rect [500 700 600 750] /AP << /N 60 0 R >>", page = "/MediaBox [0 0 0 0]")
            .put(60, form("1 0 0 rg 0 0 100 50 re f"))

        shown(pdf) { image -> assertThat(image.colorAt(550, 725)).isEqualTo(Color.RED) }
    }

    /** Le calque d'un chiffré s'écrit en clair : PdfRenderer le lit sans mot de passe. */
    @Test
    fun theOverlayOfAnEncryptedDocumentIsReadWithoutAPassword() {
        val clear = annotated("", "/Subtype /Square /Rect [100 100 200 150] /AP << /N 60 0 R >>")
            .put(60, form("1 0 0 rg 0 0 100 50 re f"))
            .write(File(folder, PAGE))
        val encrypted = File(folder, "chiffré.pdf")
        PDDocument.load(clear).use { document ->
            val policy = StandardProtectionPolicy("propriétaire", PASSWORD, AccessPermission())
            policy.encryptionKeyLength = 128
            document.protect(policy)
            document.save(encrypted)
        }

        val overlay = PDDocument.load(encrypted, PASSWORD).use { source ->
            assertThat(source.isEncrypted).isTrue()
            (build(source) as Overlay.Built).document.use { written(it, OVERLAY) }
        }
        judge(listOf(overlay)) { image -> assertThat(image.colorAt(150, 125)).isEqualTo(Color.RED) }
    }

    /** Une catégorie de ressources qui manque à l'apparence se prend dans la page, et rien de plus : ni l'image d'à côté. */
    @Test
    fun anAppearanceBorrowsFromThePageOnlyWhatItNames() {
        listOf("/Resources << /ProcSet [/PDF] >>", "").forEach { resources ->
            val pdf = annotated("", "/Subtype /Stamp /Rect [100 100 200 150] /AP << /N 60 0 R >>")
                .put(3, "<< /XObject << /Rouge 62 0 R /Lourde 63 0 R >> >>")
                .put(60, ContentPdf.stream("/Rouge Do", "/Type /XObject /Subtype /Form /BBox [0 0 100 50] $resources"))
                .put(62, form("1 0 0 rg 0 0 100 50 re f"))
                .put(63, form("% " + "x".repeat(HEAVY)))

            shown(pdf) { image -> assertThat(image.colorAt(150, 125)).isEqualTo(Color.RED) }
            assertThat(File(folder, OVERLAY).length()).isLessThan(HEAVY)
        }
    }

    /** Une apparence qui cite une forme absente ne dessine pas celle d'une autre annotation, sous le nom que PdfBox lui donnerait. */
    @Test
    fun anAppearanceDoesNotDrawThatOfAnother() {
        val annotation = { x: Int, form: Int -> "<< /Subtype /Stamp /Rect [$x 100 ${x + 100} 150] /AP << /N $form 0 R >> >>" }
        val pdf = ContentPdf.document("", more = "/MediaBox [0 0 300 300] /Annots [${annotation(0, 60)} ${annotation(150, 61)}]")
            .put(60, form("1 0 0 rg 0 0 100 50 re f"))
            .put(61, form("/Form1 Do"))

        shown(pdf) { image ->
            assertThat(image.colorAt(50, 125)).isEqualTo(Color.RED)
            assertThat(image.colorAt(200, 125)).isEqualTo(Color.WHITE)
        }
    }

    /** Un contenu que l'auteur a masqué ne se montre pas, que l'annotation le dise, sa forme ou le contenu de celle-ci. */
    @Test
    fun hiddenOptionalContentStaysHidden() {
        val marked = "/OC /Masque BDC 1 0 0 rg 0 0 100 50 re f EMC"
        val resources = "/Properties << /Masque 70 0 R >>"
        val cases = mapOf(
            "annotation" to ("/OC 70 0 R" to form("1 0 0 rg 0 0 100 50 re f")),
            "forme" to ("" to form("1 0 0 rg 0 0 100 50 re f", more = "/OC 70 0 R")),
            "contenu" to ("" to form(marked, resources)),
            "forme dans la forme" to ("" to form("/Dedans Do", "/XObject << /Dedans 71 0 R >>")),
        )
        cases.forEach { (name, case) ->
            listOf("/OFF [70 0 R]" to Color.WHITE, "" to Color.RED).forEach { (state, color) ->
                val (annotation, form) = case
                val pdf = annotated("", "/Subtype /Square /Rect [100 100 200 150] /AP << /N 60 0 R >> $annotation")
                    .put(1, "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [70 0 R] /D << $state /Order [] >> >> >>")
                    .put(60, form)
                    .put(70, "<< /Type /OCG /Name (Masque) >>")
                    .put(71, form("1 0 0 rg 0 0 100 50 re f", more = "/OC 70 0 R"))

                shown(pdf) { image -> assertWithMessage("$name, $state").that(image.colorAt(150, 125)).isEqualTo(color) }
            }
        }
    }

    /** La session lit encore l'original : cent calques n'y changent rien ; et une apparence partagée n'y pèse qu'une fois. */
    @Test
    fun theOriginalIsLeftAsItWasAndASharedAppearanceIsWrittenOnce() {
        val rects = List(SHARED) { "<< /Subtype /Square /Rect [${it * 5} 100 ${it * 5 + 4} 110] /AP << /N 60 0 R >> >>" }
        val file = ContentPdf.document("", more = "/Annots [${rects.joinToString(" ")}]")
            .put(60, form("1 0 0 rg 0 0 100 50 re f % " + "x".repeat(HEAVY), more = "/Group << /I true >>"))
            .write(File(folder, PAGE))

        PDDocument.load(file).use { source ->
            val before = written(source, "avant.pdf")
            // Écrits, et pas seulement construits : `COSWriter` parcourt les objets de l'original.
            repeat(100) { (build(source) as Overlay.Built).document.use { written(it, OVERLAY) } }
            assertThat(written(source, "après.pdf").readBytes()).isEqualTo(before.readBytes())

            (build(source) as Overlay.Built).document.use { overlay ->
                assertThat(WrittenSize.ofFullSave(overlay.document, encrypts = false) {}.bytes).isLessThan(2L * HEAVY)
                assertThat(written(overlay, OVERLAY).length()).isLessThan(2L * HEAVY)
            }
        }
    }

    @Test
    fun aPageWithNothingToDrawOrTooMuchHasNoOverlay() {
        val square = "<< /Subtype /Square /Rect [0 0 9 9] /AP << /N 60 0 R >> >>"
        val file = ContentPdf.document("", more = "/Annots [$square $square]").put(60, form("")).write(File(folder, PAGE))

        PDDocument.load(file).use { source ->
            assertThat(build(source, maxAnnotations = 1)).isEqualTo(Overlay.TooMany)
            assertThat(build(source, maxAnnotations = 2)).isInstanceOf(Overlay.Built::class.java)
            assertThrows(JobCancelledException::class.java) { build(source) { throw JobCancelledException() } }
        }
        PDDocument.load(ContentPdf.document("").write(File(folder, PAGE))).use { source ->
            assertThat(build(source)).isEqualTo(Overlay.Nothing)
        }
    }

    private fun build(source: PDDocument, maxAnnotations: Int = Int.MAX_VALUE, checkpoint: () -> Unit = {}): Overlay =
        OverlayBuilder(source, withFields = true, maxAnnotations)
            .build(PageTree.of(source.documentCatalog.cosObject) {}.slots.single(), checkpoint)

    /** [judge] l'image de la page de [pdf] avec son calque, à un pixel par point. */
    private fun shown(pdf: HandWrittenPdf, judge: (Bitmap) -> Unit) {
        val page = pdf.write(File(folder, PAGE))
        val overlay = PDDocument.load(page).use { source ->
            (build(source) as Overlay.Built).document.use { written(it, OVERLAY) }
        }
        EXPORT.writtenCase(test.methodName, page, overlay)
        judge(listOf(page, overlay), judge)
    }

    /** [judge] l'image de la première page de [files], l'une par-dessus l'autre. */
    private fun judge(files: List<File>, judge: (Bitmap) -> Unit) {
        var image: Bitmap? = null
        files.forEach { file ->
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                renderer.openPage(0).use { opened ->
                    val onto = image ?: Bitmap.createBitmap(opened.width, opened.height, Bitmap.Config.ARGB_8888)
                        .also { it.eraseColor(Color.WHITE) }
                    assertThat(opened.width to opened.height).isEqualTo(onto.width to onto.height)
                    opened.render(onto, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    image = onto
                }
            }
        }
        checkNotNull(image).also(judge).recycle()
    }

    private fun written(document: PDDocument, name: String): File =
        File(folder, name).also { file -> FullWriter.write(document, file.outputStream()) {} }

    private fun annotated(content: String, annotation: String, page: String = "/MediaBox [0 0 300 300]") =
        ContentPdf.document(content, more = "$page /Annots [<< /Type /Annot $annotation >>]")

    private fun form(content: String, resources: String = "", more: String = "") =
        ContentPdf.stream(content, "/Type /XObject /Subtype /Form /BBox [0 0 100 50] /Resources << $resources >> $more")

    /** La couleur au point ([x], [y]) de la page, l'origine en bas à gauche. */
    private fun Bitmap.colorAt(x: Int, y: Int): Int = getPixel(x, height - y)

    private fun Bitmap.pixels(): List<Int> =
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.asList()

    private companion object {
        const val PAGE = "page.pdf"
        const val OVERLAY = "calque.pdf"
        const val SHARED = 50
        const val PASSWORD = "utilisateur"

        /** Plus que tout ce que ces calques ont d'autre à écrire. */
        const val HEAVY = 20_000

        /** Une seule exécution exportée pour toute la classe, dont JUnit fait une instance par test. */
        val EXPORT by lazy { OverlayExport(InstrumentationRegistry.getInstrumentation().targetContext, "juge-calque-ecrit") }
    }
}
