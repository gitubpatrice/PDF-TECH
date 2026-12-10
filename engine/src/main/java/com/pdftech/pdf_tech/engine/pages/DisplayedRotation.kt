package com.pdftech.pdf_tech.engine.pages

import com.pdftech.pdf_tech.engine.document.identitySet
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey

/**
 * La rotation d'une page telle que PdfRenderer l'affiche (D-060, décision 6) : `CPDF_Page::GetPageRotation` et
 * `CPDF_Page::GetPageAttr` de PDFium, lus dans ses sources. PdfBox et pdf.js comptent 0 pour un `/Rotate` qui n'est pas
 * un multiple de 90 (`PDPage.getRotation`) : une page en `/Rotate 100`, que PdfRenderer affiche à 90°, resterait à 90°
 * après un quart de tour.
 *
 * - **La valeur** : le premier `/Rotate` trouvé en remontant `/Parent` depuis la page arrête la remontée, quel que soit
 *   son type. Seule une référence vers rien laisse remonter : vers un objet que la table de [document] ne déclare pas,
 *   ou vide (`N 0 obj endobj`), que PDFium ne trouve pas. Un objet déclaré `null` est quelque chose : la remontée
 *   s'arrête, à 0. Chaque dictionnaire n'est vu qu'une fois, et `/Type /Pages` n'est pas exigé.
 * - **Le nombre** : un entier se prend tel quel, un réel tronqué vers zéro, saturés aux bornes d'un `Int` (au-delà,
 *   PDFium reboucle ou rend 0 selon sa version : le cas n'est pas spécifié). Ce qui n'est pas un nombre vaut 0.
 * - **Les quarts de tour** : le nombre divisé par 90 vers zéro, réduit modulo 4, ramené dans [0, 4).
 */
internal class DisplayedRotation(document: COSDocument) {
    private val declared: Set<COSObjectKey> = document.xrefTable.keys

    /** La rotation que PdfRenderer affiche pour [page] : 0, 90, 180 ou 270 degrés. */
    fun of(page: COSDictionary): Int {
        val quarters = degrees(found(page)) / QUARTER_TURN % QUARTERS
        return (if (quarters < 0) quarters + QUARTERS else quarters) * QUARTER_TURN
    }

    /** Le premier `/Rotate` en remontant `/Parent` depuis [page], résolu ; nul s'il n'y en a pas. */
    private fun found(page: COSDictionary): COSBase? {
        val visited = identitySet<COSDictionary>()
        var node: COSDictionary? = page
        while (node != null && visited.add(node)) {
            val item = node.getItem(COSName.ROTATE)
            if (item != null && !pointsToNothing(item)) return if (item is COSObject) item.`object` else item
            node = node.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        return null
    }

    /**
     * Si [item] est une référence que PDFium ne résout pas : PdfBox donne une cible nulle à un objet vide, et `COSNull`
     * à un objet que la table ne déclare pas, comme à un objet déclaré `null`, que seule la table distingue.
     */
    private fun pointsToNothing(item: COSBase): Boolean {
        if (item !is COSObject) return false
        val target = item.`object`
        return target == null || target is COSNull && COSObjectKey(item) !in declared
    }

    private fun degrees(value: COSBase?): Int = when (value) {
        is COSInteger -> value.longValue().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        // Vers zéro, saturé aux bornes d'un Int.
        is COSFloat -> value.floatValue().toInt()
        else -> 0
    }

    private companion object {
        const val QUARTER_TURN = 90
        const val QUARTERS = 4
    }
}
