package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlin.math.max
import kotlin.math.min

/**
 * La partie d'une page que PdfRenderer affiche, en espace utilisateur (D-062, D.4, point 7) : `CPDF_Page::UpdateDimensions`
 * de PDFium, lu dans ses sources. La `/CropBox` coupée par la `/MediaBox`, l'une et l'autre héritées ([PageAttributes]).
 * Une `/MediaBox` absente, vide ou qui n'a pas quatre nombres vaut le format Letter ; une telle `/CropBox`, la `/MediaBox`.
 */
internal class DisplayedBox(document: COSDocument) {
    private val attributes = PageAttributes(document)

    /** La boîte affichée de [page] ; nulle si sa `/CropBox` est hors de sa `/MediaBox` : PdfRenderer n'en montre rien. */
    fun of(page: COSDictionary): PDRectangle? {
        val media = box(page, COSName.MEDIA_BOX) ?: PDRectangle.LETTER
        val crop = box(page, COSName.CROP_BOX) ?: return media
        // Par ses coins : d'une largeur, `PDRectangle` recalcule le coin droit, à un arrondi près, et la page peut y perdre un point.
        val shown = PDRectangle().apply {
            lowerLeftX = max(crop.lowerLeftX, media.lowerLeftX)
            lowerLeftY = max(crop.lowerLeftY, media.lowerLeftY)
            upperRightX = min(crop.upperRightX, media.upperRightX)
            upperRightY = min(crop.upperRightY, media.upperRightY)
        }
        return shown.takeIf(::hasArea)
    }

    /** La boîte [key] de [page], ses coins remis dans l'ordre ; nulle si elle n'en est pas une, ou sans aire. */
    private fun box(page: COSDictionary, key: COSName): PDRectangle? =
        rectangleOf(attributes.find(page, key))?.takeIf(::hasArea)

    private fun hasArea(box: PDRectangle) = box.width > 0 && box.height > 0
}

private const val RECTANGLE_NUMBERS = 4

/** Le rectangle qu'écrit [value], ses coins remis dans l'ordre ; nul si ce n'est pas un tableau de quatre éléments. */
internal fun rectangleOf(value: COSBase?): PDRectangle? =
    (value as? COSArray)?.takeIf { it.size() == RECTANGLE_NUMBERS }?.let(::PDRectangle)
