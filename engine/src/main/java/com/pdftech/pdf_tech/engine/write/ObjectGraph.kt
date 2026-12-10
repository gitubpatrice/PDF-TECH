package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.document.identitySet
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import java.util.IdentityHashMap

/**
 * Les objets numérotés d'un document, vus comme l'écriture incrémentale de PdfBox les voit (D-060, décision 7) : la
 * forme en ligne de chacun, ce qu'elle désigne, et ce qui a une clé. Le graphe se construit sans lire les flux. Il sert
 * à la règle de [ChangeTracker] (ce qu'un changement fait écrire), pour les objets changés comme pour ceux qu'un outil
 * annonce, et à la borne de la révision ([WrittenSize.ofRevision]) : une seule règle, que la borne ne recopie pas.
 *
 * La forme en ligne d'un objet numéroté est ce que `COSWriter` écrit dans son corps (relu par `javap`) : ses
 * dictionnaires et ses tableaux, jusqu'aux références (`COSObject`) et aux dictionnaires numérotés posés directement,
 * qu'il écrit par leur numéro. Un tableau numéroté posé directement s'écrit en ligne. Chaque forme se parcourt sans
 * récursion, chaque conteneur une fois : des objets sans numéro qui se désignent en boucle s'y arrêtent.
 *
 * Deux mots, à ne pas confondre :
 * - **numéroté** : dans le dépôt d'objets de PdfBox, à cible non nulle. C'est ce que [ChangeTracker] empreint ;
 * - **a une clé** : ce qu'en dit `COSWriter.prepareIncrement`, déclaré par la table, à cible ni nulle ni nombre. Un
 *   objet sans clé que désigne un objet écrit s'écrit lui aussi, en objet neuf : une référence vers un nombre, par
 *   exemple.
 */
internal class ObjectGraph private constructor(
    /** Les objets numérotés, par numéro. */
    val numbered: Map<COSObjectKey, COSObject>,
    /** Le numéro de chaque dictionnaire et de chaque tableau numéroté, par identité. */
    private val keyOf: Map<COSBase, COSObjectKey>,
    /** Les cibles qui ont une clé, par identité. */
    private val keyed: Set<COSBase>,
    /** Les objets numérotés dont la forme en ligne contient un objet annoncé, lui-même compris s'il est numéroté. */
    val carriers: Set<COSObjectKey>,
    /** Pour chaque objet numéroté qui n'est pas un dictionnaire, ceux dont la forme en ligne le désigne. */
    private val referencedBy: Map<COSObjectKey, Set<COSObjectKey>>,
) {
    /** Le numéro de [container], s'il est un dictionnaire ou un tableau numéroté. */
    fun keyOf(container: COSBase): COSObjectKey? = keyOf[container]

    fun dictionary(key: COSObjectKey): COSDictionary? = numbered[key]?.`object` as? COSDictionary

    /** Si [target] a une clé : `COSWriter` ne l'écrit dans une révision que marqué. */
    fun hasKey(target: COSBase): Boolean = target in keyed

    /**
     * Ce qui mène PdfBox jusqu'à [key], qui n'est pas un dictionnaire : les dictionnaires numérotés qui le désignent, en
     * remontant les objets numérotés qui n'en sont pas (un tableau `/Annots` numéroté, par exemple), et ces objets-là.
     * PdfBox n'écrit un tel objet que s'il l'atteint depuis un objet écrit.
     */
    fun pathFromDictionaries(key: COSObjectKey): Path {
        val dictionaries = mutableListOf<COSDictionary>()
        val between = mutableListOf<COSObjectKey>()
        val seen = mutableSetOf(key)
        val pending = ArrayDeque(listOf(key))
        while (pending.isNotEmpty()) {
            for (parent in referencedBy[pending.removeFirst()].orEmpty()) {
                if (!seen.add(parent)) continue
                val dictionary = dictionary(parent)
                if (dictionary != null) {
                    dictionaries += dictionary
                } else {
                    between += parent
                    pending += parent
                }
            }
        }
        return Path(dictionaries, between)
    }

    class Path(val dictionaries: List<COSDictionary>, val between: List<COSObjectKey>)

    companion object {
        /**
         * Le graphe de [document] tel qu'il est, avec les porteurs des objets [touched] (identité). [checkpoint] à
         * chaque objet et à chaque valeur : un gros document compte des centaines de milliers d'objets.
         */
        fun of(document: COSDocument, touched: Collection<COSBase>, checkpoint: () -> Unit): ObjectGraph {
            val numbered = document.objects.filter { it.`object` != null }.associateBy(::COSObjectKey)
            val declared = document.xrefTable.keys
            val keyOf = IdentityHashMap<COSBase, COSObjectKey>()
            val keyed = identitySet<COSBase>()
            numbered.forEach { (key, holder) ->
                val target = holder.`object`
                if (target is COSDictionary || target is COSArray) keyOf[target] = key
                if (key in declared && target !is COSNumber) keyed += target
            }
            val forms = Forms(keyOf, identitySet<COSBase>().apply { addAll(touched) }, checkpoint)
            numbered.forEach { (key, holder) -> forms.walk(key, holder.`object`) }
            return ObjectGraph(numbered, keyOf, keyed, forms.carriers, forms.referencedBy)
        }
    }

    /** Le parcours des formes en ligne, objet numéroté par objet numéroté. */
    private class Forms(
        private val keyOf: Map<COSBase, COSObjectKey>,
        private val touched: Set<COSBase>,
        private val checkpoint: () -> Unit,
    ) {
        val carriers = HashSet<COSObjectKey>()
        val referencedBy = HashMap<COSObjectKey, MutableSet<COSObjectKey>>()

        /** La forme en ligne de [owner], de cible [target] : chacun de ses conteneurs une fois, sans récursion. */
        fun walk(owner: COSObjectKey, target: COSBase) {
            checkpoint()
            val seen = identitySet<COSBase>()
            val pending = ArrayDeque<COSBase>().apply { addLast(target) }
            while (pending.isNotEmpty()) {
                val container = pending.removeLast()
                if (!seen.add(container)) continue
                if (container in touched) carriers += owner
                valuesOf(container).forEach { value -> visit(owner, value, pending) }
            }
        }

        private fun valuesOf(container: COSBase): Iterable<COSBase?> = when (container) {
            is COSDictionary -> container.values
            is COSArray -> container
            else -> emptyList()
        }

        private fun visit(owner: COSObjectKey, value: COSBase?, pending: ArrayDeque<COSBase>) {
            checkpoint()
            when {
                value is COSObject -> link(owner, value)
                // Un dictionnaire numéroté posé directement s'écrit par son numéro : il n'est pas de cette forme.
                value is COSDictionary && keyOf.containsKey(value) -> Unit
                value is COSDictionary || value is COSArray -> pending.addLast(value)
            }
        }

        /** Note que [owner] désigne la cible de [reference], si c'est un objet numéroté qui n'est pas un dictionnaire. */
        private fun link(owner: COSObjectKey, reference: COSObject) {
            val target = reference.`object`
            if (target != null && target !is COSDictionary) {
                referencedBy.getOrPut(COSObjectKey(reference)) { HashSet() } += owner
            }
        }
    }
}
