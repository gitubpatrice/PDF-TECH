package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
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
 *
 * Le parcours relève aussi si l'arbre est régulier ([regular]) : c'est là seulement que la visionneuse relie les rangs
 * de PdfRenderer aux places (D-062, conception de B.4, point 8).
 */
internal class PageTree private constructor(
    /** Les places de page, dans l'ordre du document. */
    val slots: List<COSDictionary>,
    /**
     * L'arbre est régulier : la racine et chaque nœud portent un tableau `/Kids` et un `/Count` égal au nombre de places
     * sous eux ; chaque enfant est un dictionnaire ; une page n'a pas de `/Kids` ; rien n'est atteint deux fois. Les
     * règles de PdfRenderer et de ce parcours ne divergent que hors de là, sur des anomalies que ses versions ne lisent
     * pas pareil.
     */
    val regular: Boolean,
) {
    /** Les pages distinctes, par identité, dans l'ordre de leur première place : ce qu'un outil change. */
    val pages: List<COSDictionary> = identitySet<COSDictionary>().let { seen -> slots.filter(seen::add) }

    companion object {
        /** Les pages sous [catalog] ; [checkpoint] à chaque enfant lu. Sans arbre lisible, aucune page. */
        fun of(catalog: COSDictionary, checkpoint: () -> Unit): PageTree {
            val root = catalog.getDictionaryObject(COSName.PAGES) as? COSDictionary
            val kids = root?.let(::kidsOf)
            return if (root != null && kids != null) {
                Walk(checkpoint).under(root, kids)
            } else {
                PageTree(listOfNotNull(root?.takeIf(::isLonePage)), regular = false)
            }
        }

        private fun kidsOf(node: COSDictionary): COSArray? = node.getDictionaryObject(COSName.KIDS) as? COSArray

        /** La racine sans tableau `/Kids` est la seule page : sans `/Kids`, ou quand son `/Count` en compte (PDFium). */
        private fun isLonePage(root: COSDictionary): Boolean =
            !root.containsKey(COSName.KIDS) || root.getInt(COSName.COUNT) in 1 until PDFIUM_PAGE_LIMIT

        /** Le `kPageMaxNum` de PDFium : un `/Count` qui l'atteint n'y compte pas. */
        private const val PDFIUM_PAGE_LIMIT = 0xFFFFF
    }

    /**
     * Un parcours de l'arbre sous sa racine, sans récursion : ses places, dans l'ordre du document, et ce qui le rend
     * irrégulier ([regular]). [checkpoint] à chaque enfant lu.
     */
    private class Walk(private val checkpoint: () -> Unit) {
        private val slots = mutableListOf<COSDictionary>()
        private val visited = identitySet<COSDictionary>()
        private val placed = identitySet<COSDictionary>()

        // Les pas à faire, le prochain au sommet : l'ordre du document, en profondeur d'abord ; un nœud se quitte après
        // ses enfants, et son `/Count` se juge alors.
        private val pending = ArrayDeque<Step>()
        private var regular = true

        fun under(root: COSDictionary, rootKids: COSArray): PageTree {
            enter(root, rootKids)
            while (pending.isNotEmpty()) {
                when (val step = pending.removeLast()) {
                    is Step.Leave -> regular = regular && countIsExact(step.node, slots.size - step.firstSlot)
                    is Step.Child -> {
                        checkpoint()
                        reach(resolved(step.base))
                    }
                }
            }
            return PageTree(slots, regular)
        }

        /** [child], un enfant lu : une page, un nœud à parcourir, ou rien de lisible. */
        private fun reach(child: COSBase?) {
            if (child !is COSDictionary) {
                regular = false
                return
            }
            val kids = kidsOf(child)
            when {
                kids == null -> {
                    slots += child
                    // Une page atteinte deux fois, ou dont `/Kids` n'est pas un tableau : les versions de PdfRenderer
                    // ne la comptent pas pareil.
                    regular = regular && placed.add(child) && !child.containsKey(COSName.KIDS)
                }
                child in visited -> regular = false
                else -> enter(child, kids)
            }
        }

        /** Parcourt [node], dont [kids] sont les enfants, le premier au sommet. */
        private fun enter(node: COSDictionary, kids: COSArray) {
            visited += node
            pending.addLast(Step.Leave(node, slots.size))
            for (index in kids.size() - 1 downTo 0) pending.addLast(Step.Child(kids.get(index)))
        }

        /** Le `/Count` de [node] dit ses [pages] places, sous la limite de PDFium. */
        private fun countIsExact(node: COSDictionary, pages: Int): Boolean =
            pages < PDFIUM_PAGE_LIMIT && (node.getDictionaryObject(COSName.COUNT) as? COSInteger)?.longValue() == pages.toLong()

        /** Ce que désigne une référence (le parseur n'en fait jamais vers une autre référence), [base] sinon. */
        private fun resolved(base: COSBase?): COSBase? = if (base is COSObject) base.`object` else base

        private sealed interface Step {
            /** Un enfant à lire. */
            class Child(val base: COSBase?) : Step

            /** Un nœud dont les enfants sont lus : ses places commencent à [firstSlot]. */
            class Leave(val node: COSDictionary, val firstSlot: Int) : Step
        }
    }
}
