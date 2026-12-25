package com.pdftech.pdf_tech.engine.text

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.hypot

/**
 * Les glyphes d'une page, tels que `PDFTextStripper` les prépare (accents fusionnés à leur lettre, doublons du faux gras
 * écartés), AVANT qu'il ne les coupe en mots : [WordBreaker] s'en charge (D-029). Un par page.
 *
 * Bytecode de PdfBox-Android 2.0.27.0 relu par `javap` (D-062, D.1) :
 * - [checkpoint] se lit à chaque glyphe, car un seul `TJ` peut en porter des millions, et PdfBox cherche les doublons de
 *   chacun parmi ses voisins ; et à chaque opérateur, car des formulaires imbriqués peuvent se redessiner sans fin sans
 *   un glyphe ;
 * - au-delà de [maxGlyphs], chaque glyphe lève : une `TextPosition` chacun, ils rempliraient le tas. [isFull] le dit,
 *   même quand PdfBox a avalé l'exception ;
 * - les articles ne séparent pas les glyphes : PdfBox chercherait chacun d'eux dans tous les rectangles de la page, tous
 *   deux au choix du fichier. PDFium ne les lit pas non plus.
 */
internal class GlyphCollector(private val maxGlyphs: Int, private val checkpoint: () -> Unit) : PDFTextStripper() {
    private var seen = 0
    private var origin = PDRectangle()
    private var glyphs: List<Glyph> = emptyList()

    /** La page porte plus de [maxGlyphs] glyphes. */
    val isFull: Boolean get() = seen > maxGlyphs

    init {
        // La seule page lue est celle que reçoit [glyphsOf] : le compteur de pages reste à zéro.
        startPage = 0
        setShouldSeparateByBeads(false)
    }

    /** Les glyphes de [page], dans l'ordre du contenu. */
    fun glyphsOf(page: PDPage): List<Glyph> {
        origin = page.cropBox
        processPage(page)
        return glyphs
    }

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        checkpoint()
        super.processOperator(operator, operands)
    }

    override fun processTextPosition(text: TextPosition) {
        checkpoint()
        seen++
        if (isFull) throw TooManyGlyphsException()
        super.processTextPosition(text)
    }

    /** La page est lue : ses glyphes sont là, regroupés ; le texte que PdfBox en composerait ne s'écrit pas. */
    override fun writePage() {
        glyphs = charactersByArticle.flatMap { article -> article.map(::toGlyph) }
    }

    /**
     * La matrice et la fin du glyphe sont translatées du coin bas gauche de la CropBox (`LegacyPDFStreamEngine`) : on
     * les ramène en espace utilisateur. L'avance se mesure de l'origine à la fin, dans le sens du texte, quel qu'il soit
     * (`widthDirAdj` ne vaut que pour un texte droit ou tourné d'un quart de tour).
     */
    private fun toGlyph(position: TextPosition): Glyph {
        val matrix = position.textMatrix
        val descriptor = position.font?.fontDescriptor
        return Glyph(
            // Le type vient de Java : un nul devient un blanc, qui coupe le mot au lieu de planter.
            text = position.unicode.orEmpty(),
            origin = Point(matrix.translateX + origin.lowerLeftX, matrix.translateY + origin.lowerLeftY),
            advance = unit(matrix.scaleX, matrix.shearY),
            up = unit(matrix.shearX, matrix.scaleY),
            size = hypot(matrix.shearX, matrix.scaleY),
            width = hypot(position.endX - matrix.translateX, position.endY - matrix.translateY),
            ascent = plausible(descriptor?.ascent, PLAUSIBLE_ASCENT, DEFAULT_ASCENT),
            descent = plausible(descriptor?.descent, PLAUSIBLE_DESCENT, DEFAULT_DESCENT),
        )
    }

    /** [units] de la police en fraction du corps, ou la valeur usuelle [default] si elle manque ou sort de [range]. */
    private fun plausible(units: Float?, range: ClosedFloatingPointRange<Float>, default: Float): Float =
        units?.div(UNITS_PER_EM)?.takeIf { it in range } ?: default

    private fun unit(x: Float, y: Float): Point {
        val length = hypot(x, y)
        return if (length == 0f) Point(1f, 0f) else Point(x / length, y / length)
    }

    private companion object {
        const val UNITS_PER_EM = 1000f
        const val DEFAULT_ASCENT = 0.8f
        const val DEFAULT_DESCENT = -0.2f
        val PLAUSIBLE_ASCENT = 0.5f..1.3f
        val PLAUSIBLE_DESCENT = -0.5f..0f
    }
}

/** La page dépasse le plafond de glyphes. Pas une `IOException`, que PdfBox avale dans un formulaire (`Do`). */
private class TooManyGlyphsException : RuntimeException()
