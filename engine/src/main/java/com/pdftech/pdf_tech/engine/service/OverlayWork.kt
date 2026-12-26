package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.client.KnownOverlay
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.overlay.Overlay
import com.pdftech.pdf_tech.engine.overlay.OverlayBuilder
import com.pdftech.pdf_tech.engine.write.BoundedOutput
import com.pdftech.pdf_tech.engine.write.FullWriter
import com.pdftech.pdf_tech.engine.write.ViewCopy
import com.pdftech.pdf_tech.engine.write.WrittenSize
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlin.concurrent.withLock

/** Les plafonds du calque d'une page (D-062, D.4) : ses [annotations] à dessiner, et ses [bytes] écrits. */
internal class OverlayLimits(val annotations: Int, val bytes: Long)

/**
 * Le calque des annotations de la page de rang [page] (D-062, D.4.3), en un pas : ce qu'en sait déjà la session ([overlays]) ;
 * sinon construit, mesuré sous [limits], sa place faite, écrit dans une copie sans nom, et donné à [overlays], que lisent les
 * rendus. Trop d'annotations, trop d'octets ou trop de mémoire de travail : la page n'en aura pas, et cela se retient. Le
 * disque plein ne se retient pas : la page se redemande, la place faite.
 */
internal class OverlayWork(
    private val page: Int,
    private val limits: OverlayLimits,
    private val overlays: PageOverlays,
) : SessionWork {
    // La copie, une fois créée : son lecteur passe au cache si le calque est prêt ; sinon tout se ferme à la fin.
    private var copy: ViewCopy? = null

    override fun next(document: AnalysedDocument, checkpoint: () -> Unit): SessionStep {
        val known = EngineRuntime.renderLock.withLock { overlays.known(page) }
        return SessionStep.Ended(if (known != null) SessionTaskEnd.Overlaid(known) else made(document, checkpoint))
    }

    private fun made(document: AnalysedDocument, checkpoint: () -> Unit): SessionTaskEnd {
        var isKept = false
        try {
            val end = try {
                document.opened.reading { built(document, checkpoint) }
            } catch (expected: TooLargeException) {
                notDrawable
            }
            if (end is SessionTaskEnd.Overlaid) {
                EngineRuntime.renderLock.withLock {
                    if (end == ready) overlays.keep(page, checkNotNull(copy).reader) else overlays.settle(page, end.overlay)
                }
                isKept = end == ready
            }
            return end
        } finally {
            if (!isKept) copy?.close()
        }
    }

    private fun built(document: AnalysedDocument, checkpoint: () -> Unit): SessionTaskEnd {
        val builder = OverlayBuilder(document.opened.document, overlays.withFields, limits.annotations)
        return when (val overlay = builder.build(document.pages(checkpoint)[page], checkpoint)) {
            Overlay.Nothing -> SessionTaskEnd.Overlaid(KnownOverlay.NOTHING)
            Overlay.TooMany -> notDrawable
            is Overlay.Built -> overlay.document.use { written(it, document, checkpoint) }
        }
    }

    /** [overlay] écrit dans [copy], s'il tient sous son plafond et sur le disque. */
    private fun written(overlay: PDDocument, document: AnalysedDocument, checkpoint: () -> Unit): SessionTaskEnd {
        val bytes = WrittenSize.ofFullSave(overlay.document, encrypts = false, limits.bytes, checkpoint).bytes
        return when {
            bytes > limits.bytes -> notDrawable
            document.workspace.makeRoom(bytes) > 0 -> SessionTaskEnd.Failed(Failure.StorageFull)
            else -> {
                val created = document.workspace.viewCopy().also { copy = it }
                val output = ParcelFileDescriptor.AutoCloseOutputStream(created.writer)
                FullWriter.write(overlay, BoundedOutput.buffered(output, bytes, checkpoint)) {}
                ready
            }
        }
    }

    private companion object {
        val ready = SessionTaskEnd.Overlaid(KnownOverlay.READY)
        val notDrawable = SessionTaskEnd.Overlaid(KnownOverlay.NOT_DRAWABLE)
    }
}
