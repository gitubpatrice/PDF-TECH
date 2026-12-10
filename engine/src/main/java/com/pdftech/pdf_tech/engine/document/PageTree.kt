package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject

/**
 * Les pages d'un document, comme PdfRenderer (PDFium) les lit : la seule énumération des pages du moteur (D-060,
 * décision 5). Elle sert aux faits, au plafond des pages, au contrôle de la réparation de PdfBox et aux outils.
 *
 * L'arbre part de `/Root /Pages`. Comme pour PDFium, un nœud est un dictionnaire qui porte un tableau `/Kids`, et tout
 * autre enfant dictionnaire est une page, quel que soit son `/Type` ; un enfant qui n'est pas un dictionnaire n'est
 * pas une page. Le `PageIterator` de PdfBox, lui, exige `/Type /Page`, et ne garde que les nœuds contre une boucle :
 * une page désignée par deux parents y sortirait deux fois, et un outil la changerait deux fois.
 *
 * Chaque nœud n'est parcouru qu'une fois, par identité, sans récursion : le parcours reste linéaire, et un arbre qui
 * boucle s'arrête. Là seulement il s'écarte de PDFium, qui reparcourt un nœud désigné par deux parents (un arbre dont
 * chaque nœud désigne deux fois le suivant y compterait 2ⁿ pages). Une page désignée deux fois occupe deux [slots],
 * comme PdfRenderer l'affiche deux fois ; elle n'est qu'une fois dans [pages].
 */
internal class PageTree private constructor(
    /** Les places de page, dans l'ordre du document. */
    val slots: List<COSDictionary>,
) {
    /** Les pages distinctes, par identité, dans l'ordre de leur première place : ce qu'un outil change. */
    val pages: List<COSDictionary> = identitySet<COSDictionary>().let { seen -> slots.filter(seen::add) }

    companion object {
        /** Les pages sous [catalog] ; [checkpoint] à chaque enfant lu. Sans arbre lisible, aucune page. */
        fun of(catalog: COSDictionary, checkpoint: () -> Unit): PageTree {
            val root = catalog.getDictionaryObject(COSName.PAGES) as? COSDictionary ?: return PageTree(emptyList())
            val slots = mutableListOf<COSDictionary>()
            val visited = identitySet<COSDictionary>().apply { add(root) }
            // Les enfants à lire, le prochain au sommet : l'ordre du document, en profondeur d'abord.
            val pending = ArrayDeque<COSBase>()
            kidsOf(root)?.let { pending.pushAll(it) }
            while (pending.isNotEmpty()) {
                checkpoint()
                val child = resolved(pending.removeLast()) as? COSDictionary ?: continue
                val kids = kidsOf(child)
                when {
                    kids == null -> slots += child
                    visited.add(child) -> pending.pushAll(kids)
                }
            }
            return PageTree(slots)
        }

        private fun kidsOf(node: COSDictionary): COSArray? = node.getDictionaryObject(COSName.KIDS) as? COSArray

        /** Met [kids] en file, le premier au sommet. */
        private fun ArrayDeque<COSBase>.pushAll(kids: COSArray) {
            for (index in kids.size() - 1 downTo 0) kids.get(index)?.let { addLast(it) }
        }

        /** Ce que désigne une référence (le parseur n'en fait jamais vers une autre référence), [base] sinon. */
        private fun resolved(base: COSBase): COSBase? = if (base is COSObject) base.`object` else base
    }
}
