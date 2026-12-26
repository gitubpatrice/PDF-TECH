package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.contract.Point
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.hypot

/**
 * Ce glyphe de PdfBox, posé en espace utilisateur. Sa matrice et sa fin sont translatées du coin bas gauche de la CropBox
 * [crop] (`LegacyPDFStreamEngine`) : on les ramène. L'avance se mesure de l'origine à la fin, dans le sens du texte, quel
 * qu'il soit (`widthDirAdj` ne vaut que pour un texte droit ou tourné d'un quart de tour).
 */
internal fun TextPosition.placedIn(crop: PDRectangle): Glyph {
    val matrix = textMatrix
    val descriptor = font?.fontDescriptor
    return Glyph(
        // Le type vient de Java : un nul devient un blanc, qui coupe le mot au lieu de planter.
        text = unicode.orEmpty(),
        origin = Point(matrix.translateX + crop.lowerLeftX, matrix.translateY + crop.lowerLeftY),
        advance = unit(matrix.scaleX, matrix.shearY),
        up = unit(matrix.shearX, matrix.scaleY),
        size = hypot(matrix.shearX, matrix.scaleY),
        width = hypot(endX - matrix.translateX, endY - matrix.translateY),
        ascent = plausible(descriptor?.ascent, LOWEST_ASCENT..HIGHEST_ASCENT, DEFAULT_ASCENT),
        descent = plausible(descriptor?.descent, LOWEST_DESCENT..0f, DEFAULT_DESCENT),
    )
}

/** [units] de la police en fraction du corps, ou la valeur usuelle [default] si elle manque ou sort de [range]. */
private fun plausible(units: Float?, range: ClosedFloatingPointRange<Float>, default: Float): Float =
    units?.div(UNITS_PER_EM)?.takeIf { it in range } ?: default

private fun unit(x: Float, y: Float): Point {
    val length = hypot(x, y)
    return if (length == 0f) Point(1f, 0f) else Point(x / length, y / length)
}

private const val UNITS_PER_EM = 1000f
private const val DEFAULT_ASCENT = 0.8f
private const val DEFAULT_DESCENT = -0.2f
private const val LOWEST_ASCENT = 0.5f
private const val HIGHEST_ASCENT = 1.3f
private const val LOWEST_DESCENT = -0.5f
