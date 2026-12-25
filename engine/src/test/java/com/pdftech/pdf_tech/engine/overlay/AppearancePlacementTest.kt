package com.pdftech.pdf_tech.engine.overlay

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix
import org.junit.jupiter.api.Test

/** Où se pose l'apparence d'une annotation (D-062, D.4) : la règle du §12.5.5 de l'ISO 32000-1, repris du prototype. */
class AppearancePlacementTest {
    private val identity = Matrix()

    @Test
    fun `an appearance drawn in page space stays where it is`() {
        val rect = rectangle(100f, 200f, 150f, 300f)

        assertPlaced(AppearancePlacement.matrix(rect, box = rect, identity), identity)
    }

    @Test
    fun `an appearance drawn at the origin is stretched onto its rectangle`() {
        val placed = AppearancePlacement.matrix(rectangle(100f, 200f, 150f, 260f), box = rectangle(0f, 0f, 10f, 20f), identity)

        assertPlaced(placed, Matrix(5f, 0f, 0f, 3f, 100f, 200f))
    }

    /** Une forme de 20 × 10, d'un quart de tour : elle occupe x de −10 à 0, et y de 0 à 20. */
    @Test
    fun `the box fitted is the one the form matrix turns`() {
        val quarterTurn = Matrix(0f, 1f, -1f, 0f, 0f, 0f)

        val placed = AppearancePlacement.matrix(rectangle(100f, 200f, 110f, 220f), box = rectangle(0f, 0f, 20f, 10f), quarterTurn)

        assertPlaced(placed, Matrix(1f, 0f, 0f, 1f, 110f, 200f))
    }

    @Test
    fun `an appearance moved by its form matrix is brought back onto its rectangle`() {
        val moved = Matrix(1f, 0f, 0f, 1f, 30f, 40f)

        val placed = AppearancePlacement.matrix(rectangle(100f, 200f, 110f, 210f), box = rectangle(0f, 0f, 10f, 10f), moved)

        assertPlaced(placed, Matrix(1f, 0f, 0f, 1f, 70f, 160f))
    }

    @Test
    fun `nothing is painted without an area, nor with a number that is not one`() {
        val box = rectangle(0f, 0f, 10f, 10f)

        assertThat(AppearancePlacement.matrix(rectangle(5f, 5f, 5f, 20f), box, identity)).isNull()
        assertThat(AppearancePlacement.matrix(box, rectangle(0f, 0f, 0f, 10f), identity)).isNull()
        assertThat(AppearancePlacement.matrix(box, box, Matrix(0f, 0f, 0f, 0f, 0f, 0f))).isNull()
        assertThat(AppearancePlacement.matrix(box, box, Matrix(Float.NaN, 0f, 0f, 1f, 0f, 0f))).isNull()
        assertThat(AppearancePlacement.matrix(box, box, Matrix(Float.MAX_VALUE, 0f, 0f, 1f, Float.MAX_VALUE, 0f))).isNull()
    }

    private fun rectangle(left: Float, bottom: Float, right: Float, top: Float) =
        PDRectangle(left, bottom, right - left, top - bottom)

    private fun assertPlaced(placed: Matrix?, expected: Matrix) {
        val numbers = numbersOf(checkNotNull(placed))
        numbersOf(expected).forEachIndexed { index, wanted -> assertThat(numbers[index]).isWithin(TOLERANCE).of(wanted) }
    }

    private fun numbersOf(matrix: Matrix) =
        listOf(matrix.scaleX, matrix.shearY, matrix.shearX, matrix.scaleY, matrix.translateX, matrix.translateY)

    private companion object {
        const val TOLERANCE = 1e-3f
    }
}
