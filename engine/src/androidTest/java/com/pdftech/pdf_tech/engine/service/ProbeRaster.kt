package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening

/**
 * L'ouvreur des documents à rendre de la sonde : le vrai ([PdfRendererOpener]), dont un rendu au cadre large de
 * [SLOW_WIDTH] pixels dort [SLOW_MILLIS] avant de dessiner, sous le verrou de rendu, comme une page lourde. Un test y
 * tient un rendu en vol, et choisit lequel par sa largeur, comme la sonde des outils lit ce qu'elle fait dans l'espace de
 * travail.
 */
internal object ProbeRaster : RasterOpener {
    const val SLOW_WIDTH = 321
    const val SLOW_MILLIS = 1_500L

    override fun open(file: ParcelFileDescriptor): RasterOpening = when (val opening = PdfRendererOpener.open(file)) {
        is RasterOpening.Opened -> RasterOpening.Opened(Slowed(opening.document))
        RasterOpening.Encrypted, RasterOpening.Unreadable -> opening
    }

    private class Slowed(private val document: RasterDocument) : RasterDocument by document {
        override fun render(page: Int, frame: PageFrame): RasterImage? {
            if (frame.width == SLOW_WIDTH) Thread.sleep(SLOW_MILLIS)
            return document.render(page, frame)
        }
    }
}
