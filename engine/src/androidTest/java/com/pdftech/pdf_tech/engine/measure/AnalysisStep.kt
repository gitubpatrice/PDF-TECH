package com.pdftech.pdf_tech.engine.measure

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.renderOnlyReasonOf
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.service.FileStamp
import com.pdftech.pdf_tech.engine.service.OverlayLimits
import com.pdftech.pdf_tech.engine.service.PdfBoxOpener
import com.pdftech.pdf_tech.engine.service.SessionAnalysis
import com.pdftech.pdf_tech.engine.service.SessionInput
import com.pdftech.pdf_tech.engine.service.SessionLimits
import com.pdftech.pdf_tech.engine.service.SessionRules
import com.pdftech.pdf_tech.engine.write.Workspace
import org.json.JSONObject

/**
 * L'analyse d'une session, mesurée (D-062, C.3.1) : la classe de production ([SessionAnalysis]), son admission et son
 * ouverture comprises, dans [workspace], sous les plafonds de Pivoter au tas de référence, qui admettent tout ce qui se
 * mesure. Le document reste ouvert jusqu'à la fin de l'échantillonnage, comme dans une session analysée : le tas au plus
 * haut compte ce que l'ouverture en garde.
 */
internal class AnalysisStep(private val request: MeasureRequest, workspace: Workspace, private val memory: MemoryProbe) {
    // Son horloge part à sa création : au début de [run], et non à la préparation, avant le lest.
    private val scope by lazy { MeasureScope(workspace, { error("entrée non demandée") }, cancelAt = null, memory) }
    private val outcome = OutcomeListener()
    private val analysis = SessionAnalysis(
        SessionRequest(0, InputRef(0), request.case.password?.let(::Password), WorkspaceRef("mesure"), analysis = true),
        SessionRules(PdfRendererOpener, SessionLimits(Limits.ROTATE, Limits.ROTATE, 0, OverlayLimits(0, 0)), pdfBox = countingPoints()),
        outcome,
        open = { true },
        originalChanged = { outcome.seen = "original changé" },
        exhausted = { true },
    )

    /** Sous le lest : l'analyse, échantillonnée, le document fermé ensuite. */
    fun run(): Ran {
        val sampler = Sampler(scope, memory).apply { start() }
        try {
            ParcelFileDescriptor.open(request.input, ParcelFileDescriptor.MODE_READ_ONLY).use { file ->
                analysis.run(SessionInput.Readable(file, FileStamp.of(file)), scope.workspace, checkNotNull(request.case.pages))
                val end = System.nanoTime()
                sampler.finish()
                analysis.close()
                return Ran(end)
            }
        } finally {
            sampler.finish()
        }
    }

    /** L'ouverture de production, dont les points passent aussi par [scope], qui les compte. */
    private fun countingPoints() = PdfBoxOpener { channel, password, main, checkpoint ->
        DocumentOpener.open(channel, password, main) {
            scope.checkpoint()
            checkpoint()
        }
    }

    /** L'analyse telle qu'elle a tourné, finie à [end]. */
    inner class Ran(private val end: Long) {
        /** Écrit l'analyse dans [fiche] ; admise si la session finit analysée. */
        fun into(fiche: JSONObject): JSONObject = fiche
            .put(Fiche.ANALYSIS, scope.toJson(end).put(Fiche.OUTCOME, outcome.seen))
            .put(Fiche.ADMITTED, outcome.seen == ANALYSED)
    }

    /** Ce que l'analyse dit à l'appli, noté. */
    private class OutcomeListener : ISessionListener.Stub() {
        @Volatile
        var seen = "aucune issue"

        override fun analysed() {
            seen = ANALYSED
        }

        override fun renderOnly(reason: Int) {
            seen = "rendu seul : ${renderOnlyReasonOf(reason)}"
        }

        override fun exhausted() {
            seen = Fiche.OUT_OF_MEMORY
        }

        override fun opened(session: ISession, pages: Int, firstPage: PageSize, hidesRevisions: Boolean) = Unit

        override fun notOpened(result: JobResult) = Unit

        override fun originalChanged() = Unit

        override fun released() = Unit
    }

    private companion object {
        const val ANALYSED = "analysée"
    }
}
