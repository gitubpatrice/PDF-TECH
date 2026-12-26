package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.os.Process
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.disguisedOutOfMemory
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening

/**
 * L'ouvreur des documents à rendre de la sonde : le vrai ([PdfRendererOpener]), perdu quand il l'est, dont un rendu
 * fait, avant de dessiner, sous le verrou de rendu et sous la marque que la session a posée, ce que dit la largeur de
 * son cadre :
 * - [SLOW_WIDTH] pixels : il dort [SLOW_MILLIS], comme une page lourde ;
 * - [COLLECTING_WIDTH] : il fait passer le ramasse-miettes de `:probe`, puis attend les finalisations qu'il a laissées ;
 * - [DYING_WIDTH] : il arrête `:probe`, comme une page qui fait planter PdfRenderer ;
 * - [FAILING_WIDTH] : il lève, comme une page que PdfRenderer refuse ;
 * - [STUCK_WIDTH] : il ne rend pas la main avant [STUCK_MILLIS], bien au-delà de toute échéance des tests, comme une
 *   page qui bloque PdfRenderer ;
 * - [EXHAUSTING_WIDTH] : il manque de mémoire ; [EXHAUSTING_DISGUISED_WIDTH] : de même, sous la forme qu'Android lui
 *   donne parfois (`meansOutOfMemory`) ;
 * - [UNWRITABLE_WIDTH] : il rend une image déjà recyclée, que rien ne peut écrire dans la réponse ;
 * - [OVERLAY_DYING_WIDTH], [OVERLAY_FAILING_WIDTH], [OVERLAY_EXHAUSTING_WIDTH] : la page se rend, et c'est son calque
 *   (D.4.3) qui arrête `:probe`, lève ou manque de mémoire.
 * Un test choisit ainsi ce que fait un rendu, comme la sonde des outils lit ce qu'elle fait dans l'espace de travail.
 */
internal object ProbeRaster : RasterOpener {
    const val SLOW_WIDTH = 321
    const val SLOW_MILLIS = 1_500L
    const val COLLECTING_WIDTH = 322
    const val DYING_WIDTH = 323
    const val FAILING_WIDTH = 324
    const val STUCK_WIDTH = 325
    const val STUCK_MILLIS = 60_000L
    const val EXHAUSTING_WIDTH = 326
    const val EXHAUSTING_DISGUISED_WIDTH = 327
    const val UNWRITABLE_WIDTH = 328
    const val OVERLAY_DYING_WIDTH = 329
    const val OVERLAY_FAILING_WIDTH = 330
    const val OVERLAY_EXHAUSTING_WIDTH = 331

    override val isSpoiled: Boolean get() = PdfRendererOpener.isSpoiled

    override val takesPassword: Boolean get() = PdfRendererOpener.takesPassword

    override val drawsFields: Boolean get() = PdfRendererOpener.drawsFields

    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening =
        when (val opening = PdfRendererOpener.open(file, password)) {
            is RasterOpening.Opened -> RasterOpening.Opened(Probed(opening.document), opening.firstPage)
            RasterOpening.Encrypted, RasterOpening.Unreadable, RasterOpening.Lost -> opening
        }

    private class Probed(private val document: RasterDocument) : RasterDocument by document {
        override fun render(page: Int, frame: PageFrame): RasterImage? {
            when (frame.width) {
                SLOW_WIDTH -> Thread.sleep(SLOW_MILLIS)
                COLLECTING_WIDTH -> collect()
                DYING_WIDTH -> die()
                FAILING_WIDTH -> error("page refusée par la sonde")
                STUCK_WIDTH -> Thread.sleep(STUCK_MILLIS)
                EXHAUSTING_WIDTH -> throw OutOfMemoryError("la sonde épuise le tas dans un rendu")
                EXHAUSTING_DISGUISED_WIDTH -> throw disguisedOutOfMemory()
            }
            return document.render(page, frame).also { if (frame.width == UNWRITABLE_WIDTH) it?.image?.recycle() }
        }

        override fun drawOver(image: RasterImage, frame: PageFrame): Boolean {
            when (frame.width) {
                OVERLAY_DYING_WIDTH -> die()
                OVERLAY_FAILING_WIDTH -> error("calque refusé par la sonde")
                OVERLAY_EXHAUSTING_WIDTH -> throw OutOfMemoryError("la sonde épuise le tas dans un calque")
            }
            return document.drawOver(image, frame)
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

/**
 * L'ouvreur de [FatalOpeningProbeService] : il arrête `:probe` pendant qu'il ouvre, comme un PDF qui fait planter
 * PdfRenderer.
 */
internal object FatalOpener : RasterOpener {
    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening = die()
}

/**
 * L'ouvreur de [SlowOpeningProbeService] : celui de la sonde, qui dort [ProbeRaster.SLOW_MILLIS] avant d'ouvrir, sous la
 * marque de l'ouverture, comme un document long à ouvrir.
 */
internal object SlowOpener : RasterOpener by ProbeRaster {
    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
        Thread.sleep(ProbeRaster.SLOW_MILLIS)
        return ProbeRaster.open(file, password)
    }
}

/**
 * L'ouvreur de [StuckOpeningProbeService] : celui de la sonde, qui, pour un document de plusieurs pages, ne rend pas la
 * main avant [ProbeRaster.STUCK_MILLIS], sous la marque de l'ouverture, comme un PDF qui bloque PdfRenderer. Un
 * document d'une page s'ouvre, et ses rendus attendent alors le verrou que l'ouverture bloquée tient.
 */
internal object StuckOpener : RasterOpener by ProbeRaster {
    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening =
        ProbeRaster.open(file, password).also { opening ->
            if (opening is RasterOpening.Opened && opening.document.pages > 1) Thread.sleep(ProbeRaster.STUCK_MILLIS)
        }
}

/** L'ouvreur de [ExhaustedOpeningProbeService] : celui de la sonde, qui laisse `:probe` épuisé une fois le document ouvert. */
internal object ExhaustedOpener : RasterOpener by ProbeRaster {
    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening =
        ProbeRaster.open(file, password).also { EngineRuntime.exhaust() }
}

/** Arrête `:probe` d'un signal qu'il ne peut ni attraper ni ignorer, comme le plantage du natif de PdfRenderer. */
private fun die(): Nothing {
    Process.killProcess(Process.myPid())
    error(":probe survit à son arrêt")
}
