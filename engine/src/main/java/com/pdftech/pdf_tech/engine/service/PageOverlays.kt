package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.client.KnownOverlay
import com.pdftech.pdf_tech.engine.client.Passage
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening

/**
 * Ce qu'une session sait des calques de ses pages (D-062, D.4.3) : ceux qui sont prêts, chacun un document d'une page dans un
 * fichier sans nom, [MAX_OVERLAYS] et [MAX_BYTES] au plus, le plus anciennement montré ou demandé oublié d'abord ; et les pages qui n'en
 * auront pas. Un calque s'ouvre par [raster] à chaque rendu, et se referme : garder des PdfRenderer ouverts tiendrait leur
 * mémoire native.
 *
 * Tout s'y fait sous le verrou de rendu du processus.
 */
internal class PageOverlays(private val raster: RasterOpener) : AutoCloseable {
    private class Ready(val file: ParcelFileDescriptor, val bytes: Long)

    // Dans l'ordre où ils ont été lus : le premier est le plus anciennement montré ou demandé.
    private val ready = LinkedHashMap<Int, Ready>(MAX_OVERLAYS, LOAD_FACTOR, true)
    private val settled = mutableMapOf<Int, KnownOverlay>()
    private var bytes = 0L

    /** Le calque dessine les champs de formulaire : PdfRenderer ne le fait pas (D.4.0). */
    val withFields: Boolean get() = !raster.drawsFields

    /**
     * Ce qu'on sait du calque de la page [page] ; nul s'il n'a pas été demandé, ou s'il est oublié. Dit prêt, il redevient le plus
     * récent (`get`, et non `containsKey`) : le rendu qui suit doit le trouver.
     */
    fun known(page: Int): KnownOverlay? = if (ready[page] != null) KnownOverlay.READY else settled[page]

    /** Garde le calque de la page [page], écrit dans [file], qui passe à ce cache ; les plus anciens laissent la place. */
    fun keep(page: Int, file: ParcelFileDescriptor) {
        val kept = Ready(file, file.statSize)
        ready[page] = kept
        bytes += kept.bytes
        while (ready.size > MAX_OVERLAYS || bytes > MAX_BYTES) forget(ready.keys.first())
    }

    /** Retient que la page [page] n'aura pas de calque : rien à dessiner, ou rien qui se dessine. */
    fun settle(page: Int, known: KnownOverlay) {
        settled[page] = known
    }

    /**
     * La réponse au rendu [rendered] de la page [page], cadrée par [frame] : son calque dessiné par-dessus, s'il est prêt, sous
     * [mark]. Un calque refusé ne se redemande pas : la page se montre sans lui, sauf si son refus perd PdfRenderer (Android 8,
     * B6), qui finit le processus. L'image ne survit qu'à une réponse qui la porte.
     *
     * @throws OutOfMemoryError le tas est épuisé, sous cette forme ou sous une autre ([meansOutOfMemory]).
     */
    fun composed(page: Int, rendered: RasterImage, frame: PageFrame, mark: RenderMark): RenderResult {
        val overlay = ready[page]
        var isAnswered = false
        try {
            val isShown = overlay != null && mark.around(Passage(page, isOverlay = true)) { isDrawn(overlay, rendered, frame) }
            if (overlay != null && !isShown) {
                forget(page)
                settle(page, KnownOverlay.NOT_DRAWABLE)
            }
            if (raster.isSpoiled) return RenderResult.OverlayRefused
            isAnswered = true
            return RenderResult.Rendered(rendered.image, rendered.page, annotationsOf(page, isShown))
        } finally {
            if (!isAnswered) rendered.image.recycle()
        }
    }

    private fun annotationsOf(page: Int, isShown: Boolean): Annotations = when {
        isShown -> Annotations.SHOWN
        settled[page] == KnownOverlay.NOTHING -> Annotations.NONE
        else -> Annotations.NOT_SHOWN
    }

    /** [overlay] dessiné sur [rendered] ; faux si PdfRenderer le refuse, ou lève : il n'a alors rien dessiné. */
    // TooGenericExceptionCaught : ce que lève PdfRenderer sur un calque fait d'un fichier hostile, une issue (R-22).
    @Suppress("TooGenericExceptionCaught")
    private fun isDrawn(overlay: Ready, rendered: RasterImage, frame: PageFrame): Boolean = try {
        opened(overlay)?.document?.use { it.drawOver(rendered, frame) } ?: false
    } catch (refused: Exception) {
        if (refused.meansOutOfMemory()) throw refused
        false
    }

    /** [overlay] ouvert sur un `dup`, que son document ferme ; nul, et ce `dup` fermé, s'il ne s'ouvre pas. */
    private fun opened(overlay: Ready): RasterOpening.Opened? {
        val given = overlay.file.dup()
        var opening: RasterOpening? = null
        try {
            opening = raster.open(given, password = null)
        } finally {
            if (opening !is RasterOpening.Opened) given.closeQuietly()
        }
        return opening as? RasterOpening.Opened
    }

    private fun forget(page: Int) {
        ready.remove(page)?.let { forgotten ->
            bytes -= forgotten.bytes
            forgotten.file.closeQuietly()
        }
    }

    /** Oublie tout : la libération de la session. */
    override fun close() {
        ready.keys.toList().forEach(::forget)
        settled.clear()
    }

    companion object {
        /** Bien plus que l'écran ne montre de pages ; chacun tient un descripteur du processus. */
        const val MAX_OVERLAYS = 64

        /** Le disque que tiennent les calques d'une session. Un calque seul n'y arrive pas ([OverlayLimits.bytes]). */
        const val MAX_BYTES = 32L * 1024 * 1024

        /** Celui de `LinkedHashMap`, que son constructeur demande avec l'ordre des accès. */
        private const val LOAD_FACTOR = 0.75f
    }
}
