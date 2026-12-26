package com.pdftech.pdf_tech.engine.service

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.Process
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.measure.Measures
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterImage
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import org.json.JSONObject
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Le budget natif du rendu (D-062, C.3.3) : pour chaque palier de pixels, [RENDERS] rendus alternés entre deux sessions,
 * à travers la frontière. L'appli garde l'image de chaque session jusqu'au rendu suivant de la même : ses deux images et
 * celles de `:probe` vivent ensemble, comme sous une visionneuse qui montre deux documents.
 *
 * Sur demande (`-e mesures 1`), avec le corpus réel, dans l'APK non debuggable, comme [RenderMeasuresTest]. Chaque
 * palier exporte sa fiche dans `partie-e/budget/` : l'issue de ses rendus, et la mémoire résidente au plus haut des deux
 * processus. Le test n'affirme que ce sans quoi un palier ne mesurerait rien : chaque image rendue a sa taille. Un
 * `:probe` mort finit la mesure, et sa fiche le dit : D-062 décide.
 */
internal class RenderBudgetTest : SessionHarness(BudgetProbeService::class.java) {
    @Test
    fun alternatedRendersAtEachTier() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        CorpusPart.REAL.assumeOnTheDevice()
        val run = ProofExport.run(context, EXPORT)
        Measures.describeDevice(run)

        val tiers = mutableListOf<Tier>()
        for (pixels in TIERS) {
            tiers += tierAt(pixels)
            ProofExport.write(File(run, "budget.json"), tiers.map(Tier::json))
            if (!tiers.last().held) break
        }

        val wrong = tiers.flatMap { tier -> tier.pixels.filter { abs(it - tier.asked) > tier.asked / 100 } }
        assertWithMessage("images d'une autre taille que leur palier").that(wrong).isEmpty()
    }

    /** Les rendus alternés de [asked] pixels, jusqu'au premier qui ne rend pas d'image. */
    private fun tierAt(asked: Long): Tier {
        val frame = PageFrame(width = 1, maxPixels = asked)
        val opened = DOCUMENTS.map { open(Corpus.file(it)) }
        val pid = checkNotNull(pidOf(PROBE))
        val held = arrayOfNulls<Bitmap>(opened.size)
        val pixels = mutableListOf<Long>()
        var issue = RENDERED
        for (turn in 0 until RENDERS) {
            val side = turn % opened.size
            held[side]?.recycle()
            held[side] = null
            val rendering = render(opened[side], 0, frame)
            if (rendering !is Rendering.Rendered) {
                issue = "$rendering au rendu $turn"
                break
            }
            held[side] = rendering.image
            pixels += rendering.image.width.toLong() * rendering.image.height
        }
        val tier = Tier(asked, pixels, issue, sameProcess = pidOf(PROBE) == pid, residentPeak(pid), residentPeak(Process.myPid()))
        held.forEach { it?.recycle() }
        opened.forEach { it.close() }
        opened.forEach(::ended)
        return tier
    }

    /** La mémoire résidente au plus haut du processus [pid], en Kio (`VmHWM`) ; -1 s'il est mort. */
    private fun residentPeak(pid: Int): Long {
        val status = File("/proc/$pid/status")
        val line = if (status.canRead()) status.readLines().firstOrNull { it.startsWith("VmHWM:") } else null
        return line?.filter(Char::isDigit)?.toLong() ?: -1
    }

    /** Ce qu'a donné le palier de [asked] pixels ; les deux mémoires en Kio. */
    private class Tier(
        val asked: Long,
        val pixels: List<Long>,
        val issue: String,
        val sameProcess: Boolean,
        val enginePeak: Long,
        val appPeak: Long,
    ) {
        /** Tous les rendus ont rendu leur image, dans un seul `:probe`. */
        val held: Boolean get() = sameProcess && pixels.size == RENDERS

        fun json(): JSONObject = JSONObject().put("pixels", asked).put("rendered", pixels.size).put("issue", issue)
            .put("same_process", sameProcess).put("engine_peak_kib", enginePeak).put("app_peak_kib", appPeak)
    }

    private companion object {
        const val EXPORT = "budget"
        const val RENDERED = "Rendered"
        const val RENDERS = 20

        /** Les paliers de la règle de C.3, en pixels. */
        val TIERS = listOf(8_000_000L, 16_000_000L, 32_000_000L)

        /** Une page lourde, et une page de texte : une par session. */
        val DOCUMENTS = listOf("reel/cartes-acrobat-63-mio.pdf", "reel/word-365-hybride.pdf")
    }
}

/** La sonde dont les images dépassent le plafond de `PageFit` : celles de [BudgetOpener]. */
class BudgetProbeService : ProbeService() {
    override val raster: RasterOpener get() = BudgetOpener
}

/**
 * L'ouvreur de [BudgetProbeService] : PdfRenderer, dont l'image a les pixels que demande le cadre, au-delà même du
 * plafond de la production (`PageFit.MAX_PIXELS`), pour la page entière.
 */
private object BudgetOpener : RasterOpener {
    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
        val renderer = PdfRenderer(file)
        return RasterOpening.Opened(BudgetDocument(renderer), renderer.openPage(0).use(::sizeOf))
    }

    fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width.toFloat(), page.height.toFloat())
}

private class BudgetDocument(private val renderer: PdfRenderer) : RasterDocument {
    override val pages: Int = renderer.pageCount

    override fun render(page: Int, frame: PageFrame): RasterImage = renderer.openPage(page).use { opened ->
        val size = BudgetOpener.sizeOf(opened)
        val scale = sqrt(frame.maxPixels / (size.width.toDouble() * size.height)).toFloat()
        val image = Bitmap.createBitmap(
            (size.width * scale).roundToInt(),
            (size.height * scale).roundToInt(),
            Bitmap.Config.ARGB_8888,
        )
        image.eraseColor(Color.WHITE)
        opened.render(image, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        RasterImage(image, size)
    }

    override fun drawOver(image: RasterImage, frame: PageFrame): Boolean = error("un calque que le budget ne demande pas")

    override fun close() = renderer.close()
}
