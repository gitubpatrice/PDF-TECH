package com.pdftech.pdf_tech.engine.pages

import com.tom_roush.pdfbox.cos.COSArray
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
        val left = max(crop.lowerLeftX, media.lowerLeftX)
        val bottom = max(crop.lowerLeftY, media.lowerLeftY)
        val width = min(crop.upperRightX, media.upperRightX) - left
        val height = min(crop.upperRightY, media.upperRightY) - bottom
        return PDRectangle(left, bottom, width, height).takeIf(::hasArea)
    }

    /** La boîte [key] de [page], ses coins remis dans l'ordre ; nulle si elle n'en est pas une, ou sans aire. */
    private fun box(page: COSDictionary, key: COSName): PDRectangle? =
        (attributes.find(page, key) as? COSArray)?.takeIf { it.size() == NUMBERS }?.let(::PDRectangle)?.takeIf(::hasArea)

    private fun hasArea(box: PDRectangle) = box.width > 0 && box.height > 0

    private companion object {
        const val NUMBERS = 4
    }
}
