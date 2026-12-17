package com.pdftech.pdf_tech.engine.raster

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageRender
import com.pdftech.pdf_tech.engine.contract.PageSize
import java.io.IOException

/**
 * Ouvre un document pour en rendre les pages (D-062, B5.3) : PdfRenderer en production ([PdfRendererOpener]) ; les
 * tests le ralentissent. Appelé sous le verrou de rendu du processus, comme tout ce qui touche PdfRenderer : PDFium
 * n'est pas sûr entre fils.
 */
internal fun interface RasterOpener {
    /**
     * Ouvre [file]. Ouvert, le document en devient propriétaire, et le ferme avec lui ; refusé, ou s'il lève, [file]
     * reste à l'appelant.
     */
    fun open(file: ParcelFileDescriptor): RasterOpening
}

/** Ce que rend l'ouverture d'un document à rendre. */
internal sealed interface RasterOpening {
    class Opened(val document: RasterDocument) : RasterOpening

    /** Chiffré : PdfRenderer ne reçoit pas de mot de passe avant l'API 35, et ne connaît pas tous les procédés. */
    data object Encrypted : RasterOpening

    /** Pas un PDF que PdfRenderer sache lire, ou un PDF sans page. */
    data object Unreadable : RasterOpening
}

/** Un document ouvert pour en rendre les pages ; ses appels se font sous le verrou de rendu ([RasterOpener]). */
internal interface RasterDocument : AutoCloseable {
    /** Le nombre de pages, au moins une. */
    val pages: Int

    /** La taille de la page [page] (de 0), sa rotation appliquée. */
    fun pageSize(page: Int): PageSize

    /**
     * L'image de la page [page] (de 0), cadrée par [frame] ([PageFit]), sur fond blanc ; nulle si la région du cadre
     * manque la page. L'appelant possède l'image.
     */
    fun render(page: Int, frame: PageFrame): RasterImage?

    override fun close()
}

/** L'image d'une page, et la taille de la page. */
internal class RasterImage(val image: Bitmap, val page: PageSize)

/**
 * PdfRenderer, repris de `PdfSession` de Read Files Tech (3f474a8, `PdfService.kt:239-271`) par recopie relue (D-062,
 * B7). Il dessine sur une image TRANSPARENTE : le blanc d'une page ne s'y dessine pas, d'où le fond blanc d'abord.
 */
internal object PdfRendererOpener : RasterOpener {
    override fun open(file: ParcelFileDescriptor): RasterOpening = try {
        val renderer = PdfRenderer(file)
        if (renderer.pageCount > 0) {
            RasterOpening.Opened(PdfRendererDocument(renderer))
        } else {
            // Fermer le document ferme [file] : l'appelant ne le ferme qu'une fois de plus, sans effet.
            renderer.close()
            RasterOpening.Unreadable
        }
    } catch (expected: SecurityException) {
        // Le mot de PdfRenderer pour « chiffré » : un mot de passe, ou un procédé que PDFium ne connaît pas (PubSec).
        RasterOpening.Encrypted
    } catch (expected: IOException) {
        RasterOpening.Unreadable
    }
}

private class PdfRendererDocument(private val renderer: PdfRenderer) : RasterDocument {
    override val pages: Int = renderer.pageCount

    override fun pageSize(page: Int): PageSize = renderer.openPage(page).use(::sizeOf)

    override fun render(page: Int, frame: PageFrame): RasterImage? = renderer.openPage(page).use { opened ->
        val size = sizeOf(opened)
        PageFit.render(size, frame)?.let { plan -> RasterImage(drawn(opened, plan), size) }
    }

    override fun close() = renderer.close()

    /** [page] dessinée selon [plan], sur fond blanc. */
    private fun drawn(page: PdfRenderer.Page, plan: PageRender): Bitmap {
        val image = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        var drawn = false
        try {
            image.eraseColor(Color.WHITE)
            if (plan.scale > 0f) {
                val transform = Matrix().apply {
                    setScale(plan.scale, plan.scale)
                    postTranslate(plan.dx, plan.dy)
                }
                page.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
            drawn = true
        } finally {
            // Ses pixels sont dans le tas natif : une image ratée est rendue tout de suite, pas au ramasse-miettes.
            if (!drawn) image.recycle()
        }
        return image
    }

    private fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width.toFloat(), page.height.toFloat())
}
