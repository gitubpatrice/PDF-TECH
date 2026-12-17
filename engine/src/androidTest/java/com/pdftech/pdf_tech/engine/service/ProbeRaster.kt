package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening

/**
 * L'ouvreur des documents à rendre de la sonde : le vrai ([PdfRendererOpener]), perdu quand il l'est, dont un rendu au
 * cadre large de [SLOW_WIDTH] pixels dort [SLOW_MILLIS] avant de dessiner, sous le verrou de rendu, comme une page
 * lourde ; un rendu au cadre large de [COLLECTING_WIDTH] pixels fait d'abord passer le ramasse-miettes de `:probe`,
 * puis attend les finalisations qu'il a laissées. Un test choisit ainsi ce que fait un rendu par sa largeur, comme la
 * sonde des outils lit ce qu'elle fait dans l'espace de travail.
 */
internal object ProbeRaster : RasterOpener {
    const val SLOW_WIDTH = 321
    const val SLOW_MILLIS = 1_500L
    const val COLLECTING_WIDTH = 322

    override val isSpoiled: Boolean get() = PdfRendererOpener.isSpoiled

    override fun open(file: ParcelFileDescriptor): RasterOpening = when (val opening = PdfRendererOpener.open(file)) {
        is RasterOpening.Opened -> RasterOpening.Opened(Probed(opening.document), opening.firstPage)
        RasterOpening.Encrypted, RasterOpening.Unreadable, RasterOpening.Lost -> opening
    }

    private class Probed(private val document: RasterDocument) : RasterDocument by document {
        override fun render(page: Int, frame: PageFrame): RasterImage? {
            when (frame.width) {
                SLOW_WIDTH -> Thread.sleep(SLOW_MILLIS)
                COLLECTING_WIDTH -> collect()
            }
            return document.render(page, frame)
        }

        /** Le ramasse-miettes, puis les finalisations : deux fois, ce qu'une finalisation libère y passant aussi. */
        // ExplicitGarbageCollectionCall : ce que la sonde éprouve est ce que fait la finalisation d'un objet ramassé.
        @Suppress("ExplicitGarbageCollectionCall")
        private fun collect() {
            repeat(2) {
                Runtime.getRuntime().gc()
                System.runFinalization()
            }
        }
    }
}
