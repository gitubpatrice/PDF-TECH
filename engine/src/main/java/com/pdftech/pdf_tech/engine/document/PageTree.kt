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
 * L'arbre part de `/Root /Pages`. Un nœud est un dictionnaire qui porte un tableau `/Kids`, et tout autre enfant
 * dictionnaire est une page, quel que soit son `/Type` ; un enfant qui n'est pas un dictionnaire n'est pas une page. Le
 * `PageIterator` de PdfBox, lui, exige `/Type /Page`, et ne garde que les nœuds contre une boucle : une page désignée
 * par deux parents y sortirait deux fois, et un outil la changerait deux fois.
 *
 * La racine sans tableau `/Kids` est elle-même l'unique page, si elle n'a pas de `/Kids` du tout ou si son `/Count`
 * est positif ; sinon, le document n'a aucune page. PdfRenderer l'affiche ainsi (D-061, E4, D9) : sans cela, Pivoter
 * finirait en `Done` sans avoir rien tourné.
 *
 * PdfRenderer ne range pas toujours les pages ainsi, et ses versions ne s'accordent pas entre elles (mesuré sous
 * Android 8 et 14, `PageTreeOracleTest`) : il compte les pages par le `/Count` de la racine quand il est positif ; un
 * enfant qui n'est pas un dictionnaire y prend un rang qui ne s'ouvre pas ; un enfant dont `/Kids` n'est pas un
 * tableau est une page sous Android 8, et n'en est pas une sous Android 14. Le moteur garde la règle qui contient toute
 * page qu'une version affiche : un outil qui change toutes les pages, comme Pivoter, n'en laisse aucune de côté. Un
 * outil qui choisira des pages par leur rang devra prendre les rangs de PdfRenderer.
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
            val kids = kidsOf(root)
            return PageTree(if (kids == null) listOfNotNull(root.takeIf(::isLonePage)) else slotsUnder(root, kids, checkpoint))
        }

        /** Les places de page sous [root], dont [rootKids] sont les enfants. */
        private fun slotsUnder(root: COSDictionary, rootKids: COSArray, checkpoint: () -> Unit): List<COSDictionary> {
            val slots = mutableListOf<COSDictionary>()
            val visited = identitySet<COSDictionary>().apply { add(root) }
            // Les enfants à lire, le prochain au sommet : l'ordre du document, en profondeur d'abord.
            val pending = ArrayDeque<COSBase>().apply { pushAll(rootKids) }
            while (pending.isNotEmpty()) {
                checkpoint()
                val child = resolved(pending.removeLast()) as? COSDictionary ?: continue
                val kids = kidsOf(child)
                when {
                    kids == null -> slots += child
                    visited.add(child) -> pending.pushAll(kids)
                }
            }
            return slots
        }

        private fun kidsOf(node: COSDictionary): COSArray? = node.getDictionaryObject(COSName.KIDS) as? COSArray

        /** La racine sans tableau `/Kids` est la seule page : sans `/Kids`, ou quand son `/Count` en compte (PDFium). */
        private fun isLonePage(root: COSDictionary): Boolean =
            !root.containsKey(COSName.KIDS) || root.getInt(COSName.COUNT) in 1 until PDFIUM_PAGE_LIMIT

        /** Met [kids] en file, le premier au sommet. */
        private fun ArrayDeque<COSBase>.pushAll(kids: COSArray) {
            for (index in kids.size() - 1 downTo 0) kids.get(index)?.let { addLast(it) }
        }

        /** Ce que désigne une référence (le parseur n'en fait jamais vers une autre référence), [base] sinon. */
        private fun resolved(base: COSBase): COSBase? = if (base is COSObject) base.`object` else base

        /** Le `kPageMaxNum` de PDFium : un `/Count` qui l'atteint n'y compte pas. */
        private const val PDFIUM_PAGE_LIMIT = 0xFFFFF
    }
}
