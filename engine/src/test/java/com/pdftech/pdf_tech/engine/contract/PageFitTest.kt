package com.pdftech.pdf_tech.engine.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** La règle unique par laquelle l'écran pose une page et `:pdf` la rend (repris de Read Files Tech, D-062 B7). */
class PageFitTest {
    private val a4 = PageSize(595f, 842f)

    /** Où tombe dans l'image un point (x, y) de la page. */
    private fun PageRender.at(x: Float, y: Float) = (x * scale + dx) to (y * scale + dy)

    private fun whole(width: Int, maxPixels: Long = Long.MAX_VALUE) = PageFrame(width, maxPixels = maxPixels)

    @Test
    fun `a page fills the column's width, its height in its own ratio`() {
        assertThat(PageFit.boxHeight(a4, 1080)).isEqualTo(1528)
        assertThat(PageFit.boxHeight(PageSize(842f, 595f), 1080)).isEqualTo(763)
    }

    @Test
    fun `a page of an extreme ratio, or of no size, gets a bounded box`() {
        assertThat(PageFit.boxHeight(PageSize(1f, 100_000f), 1000)).isEqualTo(16_000)
        assertThat(PageFit.boxHeight(PageSize(100_000f, 1f), 1000)).isEqualTo(63)
        assertThat(PageFit.boxHeight(PageSize(0f, 842f), 1000)).isEqualTo(1000)
        assertThat(PageFit.boxHeight(PageSize(Float.NaN, 842f), 1000)).isEqualTo(1000)
    }

    @Test
    fun `the whole page fills its image, corner to corner`() {
        val render = requireNotNull(PageFit.render(a4, whole(1080)))

        assertThat(render.width to render.height).isEqualTo(1080 to 1528)
        val (left, top) = render.at(0f, 0f)
        val (right, bottom) = render.at(595f, 842f)
        assertThat(left).isWithin(0.5f).of(0f)
        assertThat(top).isWithin(0.5f).of(0f)
        assertThat(right).isWithin(0.5f).of(1080f)
        assertThat(bottom).isWithin(0.5f).of(1528f)
    }

    @Test
    fun `a region is rendered alone, the page shifted under it`() {
        // Le quart en bas à droite d'une page A4, dans une colonne zoomée trois fois.
        val frame = PageFrame(3240, PixelRect(1620, 2292, 3240, 4584), Long.MAX_VALUE)
        val render = requireNotNull(PageFit.render(a4, frame))

        assertThat(render.width to render.height).isEqualTo(1620 to 2292)
        val (x, y) = render.at(595f / 2, 842f / 2)
        assertThat(x).isWithin(1f).of(0f)
        assertThat(y).isWithin(1f).of(0f)
    }

    @Test
    fun `a render past its pixels is smaller than the region, and never past the engine's cap`() {
        val render = requireNotNull(PageFit.render(a4, whole(1080, maxPixels = 400_000)))
        assertThat(render.width.toLong() * render.height).isAtMost(400_000)
        assertThat(render.width.toFloat() / render.height).isWithin(0.01f).of(1080f / 1528)
        assertThat(render.at(595f, 842f).first).isWithin(1f).of(render.width.toFloat())

        val huge = requireNotNull(PageFit.render(PageSize(1f, 100_000f), whole(100_000)))
        assertThat(huge.width.toLong() * huge.height).isAtMost(PageFit.MAX_PIXELS)
    }

    @Test
    fun `a region one pixel thin is not rendered past the engine's cap either`() {
        val column = 50_000_000
        for (thin in listOf(PixelRect(0, 0, 1, column), PixelRect(0, 0, column, 1))) {
            val render = requireNotNull(PageFit.render(a4, PageFrame(column, thin, Long.MAX_VALUE)))
            assertThat(render.width.toLong() * render.height).isAtMost(PageFit.MAX_PIXELS)
        }
    }

    @Test
    fun `a page clamped in its box is centred in it, with a margin`() {
        val render = requireNotNull(PageFit.render(PageSize(1f, 100f), whole(160)))

        // Une boîte seize fois plus haute que large : la page, cent fois, y fait 25,6 px de large, en son milieu.
        assertThat(render.width to render.height).isEqualTo(160 to 2560)
        assertThat(render.at(0f, 0f).first).isWithin(0.5f).of((160 - 25.6f) / 2)
        assertThat(render.at(1f, 100f).second).isWithin(0.5f).of(2560f)
    }

    @Test
    fun `a region off the page renders nothing, and a page of no size draws nothing`() {
        assertThat(PageFit.render(a4, PageFrame(1080, PixelRect(0, 2000, 1080, 2500), Long.MAX_VALUE))).isNull()
        assertThat(requireNotNull(PageFit.render(PageSize(0f, 0f), whole(100))).scale).isEqualTo(0f)
    }

    @Test
    fun `a frame without width or pixels is a programming error`() {
        assertThrows<IllegalArgumentException> { PageFrame(0, maxPixels = 1) }
        assertThrows<IllegalArgumentException> { PageFrame(1080, maxPixels = 0) }
    }
}
