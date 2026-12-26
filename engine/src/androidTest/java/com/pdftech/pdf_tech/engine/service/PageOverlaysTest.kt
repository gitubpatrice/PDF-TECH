package com.pdftech.pdf_tech.engine.service

import android.graphics.Bitmap
import android.graphics.Color
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.KnownOverlay
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.ContentPdf
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Le cache des calques d'une session (D-062, D.4.3) : ses deux bornes, ce qu'il ferme, et ce qu'il fait d'un calque refusé. */
class PageOverlaysTest {
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "calque-cache")

    @Before
    fun setUp() {
        folder.deleteRecursively()
        folder.mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /** Un calque de trop : le plus anciennement montré s'oublie, son fichier fermé ; fermé, le cache n'en tient plus aucun. */
    @Test
    fun theOverlayShownLongestAgoLeavesItsPlace() {
        val overlays = PageOverlays(Drawing { true })
        val files = List(PageOverlays.MAX_OVERLAYS + 1) { file(bytes = 1) }
        files.dropLast(1).forEachIndexed(overlays::keep)
        assertThat(shown(overlays, page = 0)).isEqualTo(Annotations.SHOWN)

        overlays.keep(files.lastIndex, files.last())

        assertThat(files.indices.filter { overlays.known(it) == null }).containsExactly(1)
        assertThat(files.indices.filterNot { files[it].fileDescriptor.valid() }).containsExactly(1)
        assertThat(shown(overlays, page = 1)).isEqualTo(Annotations.NOT_SHOWN)

        overlays.close()
        assertThat(files.none { it.fileDescriptor.valid() }).isTrue()
        assertThat(overlays.known(0)).isNull()
    }

    /** Dit prêt, un calque ne s'oublie pas avant le rendu qui suit, un autre serait-il prêt entre-temps. */
    @Test
    fun anOverlaySaidReadyIsNotTheNextForgotten() {
        PageOverlays(Drawing { true }).use { overlays ->
            repeat(PageOverlays.MAX_OVERLAYS) { overlays.keep(it, file(bytes = 1)) }
            assertThat(overlays.known(0)).isEqualTo(KnownOverlay.READY)

            overlays.keep(PageOverlays.MAX_OVERLAYS, file(bytes = 1))

            assertThat(shown(overlays, page = 0)).isEqualTo(Annotations.SHOWN)
        }
    }

    /** Trop d'octets : autant de calques s'oublient qu'il en faut, et la place des oubliés revient. */
    @Test
    fun overlaysLeaveUntilTheirBytesFit() {
        PageOverlays(Drawing { true }).use { overlays ->
            repeat(3) { overlays.keep(it, file(PageOverlays.MAX_BYTES / 4)) }

            overlays.keep(3, file(PageOverlays.MAX_BYTES * 3 / 4))
            assertThat((0..3).filter { overlays.known(it) != null }).containsExactly(2, 3)

            overlays.keep(4, file(PageOverlays.MAX_BYTES / 4))
            assertThat((0..4).filter { overlays.known(it) != null }).containsExactly(3, 4)
        }
    }

    /** Un calque d'une autre taille que la page ne se dessine pas ; la page se montre, et il ne se redemande pas. */
    @Test
    fun anOverlayOfAnotherSizeIsNotDrawn() {
        val pdf = ContentPdf.document("1 0 0 rg 0 0 612 792 re f").write(File(folder, "calque.pdf"))
        for ((width, expected) in mapOf(612f to Annotations.SHOWN, 611f to Annotations.NOT_SHOWN)) {
            PageOverlays(PdfRendererOpener).use { overlays ->
                overlays.keep(0, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                val page = image(PageSize(width, 792f))

                val result = overlays.composed(0, page, FRAME, mark()) as RenderResult.Rendered

                val isShown = expected == Annotations.SHOWN
                assertWithMessage("$width").that(result.annotations).isEqualTo(expected)
                assertWithMessage("$width").that(result.image.getPixel(50, 50)).isEqualTo(if (isShown) Color.RED else Color.WHITE)
                assertThat(overlays.known(0)).isEqualTo(if (isShown) KnownOverlay.READY else KnownOverlay.NOT_DRAWABLE)
            }
        }
    }

    /** Le tas épuisé par un calque, sous ses deux formes, n'est pas un refus : il repart, et l'image se recycle. */
    @Test
    fun aHeapExhaustedByAnOverlayIsNotARefusal() {
        for (exhaustion in listOf(OutOfMemoryError("la sonde épuise le tas dans un calque"), disguisedOutOfMemory())) {
            PageOverlays(Drawing { throw exhaustion }).use { overlays ->
                overlays.keep(0, file(bytes = 1))
                val page = image()

                assertThat(runCatching { overlays.composed(0, page, FRAME, mark()) }.exceptionOrNull()).isSameInstanceAs(exhaustion)

                assertThat(page.image.isRecycled).isTrue()
                assertThat(overlays.known(0)).isEqualTo(KnownOverlay.READY)
            }
        }
    }

    /** Un refus qui perd PdfRenderer ne rend pas d'image, et ne laisse ouvert ni le calque, ni ce qu'on en avait donné. */
    @Test
    fun aRefusalThatSpoilsPdfRendererGivesNoImageAndLeavesNoFileOpen() {
        PageOverlays(TestOpener(copies = RasterOpening.Unreadable, losesOnRefusal = true)).use { overlays ->
            overlays.keep(0, file(bytes = 1))
            val page = image()

            assertThat(overlays.composed(0, page, FRAME, mark())).isEqualTo(RenderResult.OverlayRefused)

            assertThat(page.image.isRecycled).isTrue()
            assertThat(descriptorsOnCopies()).isEqualTo(0)
        }
    }

    /** Ce que la page [page], rendue, montre de ses annotations. */
    private fun shown(overlays: PageOverlays, page: Int): Annotations =
        (overlays.composed(page, image(), FRAME, mark()) as RenderResult.Rendered).also { it.image.recycle() }.annotations

    private fun image(size: PageSize = PageSize(612f, 792f)) =
        RasterImage(Bitmap.createBitmap(100, 129, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }, size)

    private fun mark() = RenderMark(folder)

    /** Un fichier de [bytes] octets, dans `view/` comme une copie sans nom, ouvert en lecture. */
    private fun file(bytes: Long): ParcelFileDescriptor {
        val file = File(File(folder, "view").apply { mkdirs() }, "calque")
        RandomAccessFile(file, "rw").use { it.setLength(bytes) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
    }

    /** Un ouvreur dont tout document se dessine par [draw]. */
    private class Drawing(private val draw: () -> Boolean) : RasterOpener {
        override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening = RasterOpening.Opened(
            object : RasterDocument {
                override val pages = 1

                override fun render(page: Int, frame: PageFrame): RasterImage? = null

                override fun drawOver(image: RasterImage, frame: PageFrame): Boolean = draw()

                override fun close() = file.close()
            },
            firstPage = PageSize(1f, 1f),
        )
    }

    private companion object {
        val FRAME = PageFrame(100, maxPixels = 100_000)
    }
}
