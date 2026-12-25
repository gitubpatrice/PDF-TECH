package com.pdftech.pdf_tech.engine.pages

import com.pdftech.pdf_tech.engine.document.identitySet
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey

/**
 * Les entrées d'une page de [document] qui s'héritent, telles que PDFium les trouve (`CPDF_Page::GetPageAttr`, lu dans ses
 * sources) : la première en remontant `/Parent` depuis la page arrête la remontée, quel que soit son type. Seule une
 * référence vers rien laisse remonter : vers un objet que la table ne déclare pas, ou vide (`N 0 obj endobj`), que PDFium
 * ne trouve pas. Un objet déclaré `null` est quelque chose : la remontée s'arrête. Chaque dictionnaire n'est vu qu'une
 * fois, et `/Type /Pages` n'est pas exigé.
 */
internal class PageAttributes(document: COSDocument) {
    private val declared: Set<COSObjectKey> = document.xrefTable.keys

    /** L'entrée [key] de [page], ou celle dont elle hérite, résolue ; nulle s'il n'y en a pas. */
    fun find(page: COSDictionary, key: COSName): COSBase? {
        val visited = identitySet<COSDictionary>()
        var node: COSDictionary? = page
        while (node != null && visited.add(node)) {
            val item = node.getItem(key)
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
}
