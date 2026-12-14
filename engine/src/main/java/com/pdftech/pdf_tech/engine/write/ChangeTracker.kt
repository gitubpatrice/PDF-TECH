package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.document.orderedIdentitySet
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSUpdateInfo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Ce qu'un changement fait écrire à un ajout incrémental, par la règle de [ChangeTracker] : les objets numérotés
 * changés ([keys]), les dictionnaires à passer à `saveIncremental` ([dictionaries], un ensemble par identité, comme
 * PdfBox les retrouve) et les objets à marquer `needToBeUpdated` ([flagged]).
 *
 * [dictionaries] suit l'ordre des numéros des objets changés : `COSWriter` les met dans sa file dans l'ordre où
 * l'ensemble les rend (`objectsToWrite.addAll`), et les écrit ainsi. Deux exécutions d'une même demande écrivent
 * donc la même révision, au second élément de `/ID` près, que PdfBox tire de l'heure.
 */
internal class Changes(
    val keys: Set<COSObjectKey>,
    val dictionaries: Set<COSDictionary>,
    val flagged: Set<COSObjectKey>,
) {
    /** Si [other] ne fait rien écrire que celle-ci ne fasse écrire : ses dictionnaires passés, ses objets marqués. */
    fun covers(other: Changes): Boolean =
        dictionaries.containsAll(other.dictionaries) && flagged.containsAll(other.flagged)
}

/**
 * Les objets numérotés qu'une modification a changés, pour un ajout incrémental, et ce qu'ils font écrire.
 *
 * Ce que PdfBox écrit en incrémental (`COSWriter`, PdfBox-Android 2.0.27, relu par `javap`) : chaque dictionnaire
 * qu'on lui passe, d'office ; puis, parmi les objets existants que désigne un objet écrit, ceux qui sont marqués
 * `needToBeUpdated` (sur l'objet ou sur sa référence). Un objet existant changé, ni passé ni marqué, disparaît sans
 * erreur. Un dictionnaire passé ET marqué est écrit deux fois, dès qu'un objet écrit le désigne : le constructeur met
 * l'ensemble dans sa file sans le noter comme prévu (vu sur l'appareil : un objet deux fois dans la même table, que
 * pyHanko refuse de lire). D'où **la règle**, appliquée à des objets numérotés à écrire ([carried]) : un dictionnaire
 * est passé, sans drapeau ; un autre objet (un tableau, qu'on ne peut pas passer) est marqué, avec les objets qui
 * mènent à lui, et les dictionnaires qui le désignent sont passés ; tout autre drapeau est levé, y compris ceux que
 * PdfBox aurait posés.
 *
 * La règle sert deux fois (D-060, décision 7) :
 * - à l'enregistrement, sur les objets changés ([changes]). Plutôt que de compter sur chaque modification pour nommer
 *   ce qu'elle touche, une empreinte de chaque objet numéroté est prise avant ([snapshot]) et comparée après.
 *   L'empreinte est un SHA-256 du contenu sous une forme canonique ([CanonicalForm]) : un objet neuf rattaché à un
 *   objet numéroté change l'empreinte de celui-ci, qui sera donc écrit, et PdfBox écrit l'objet neuf avec lui ;
 * - au plan, sur les porteurs des objets qu'un outil annonce ([predicted]) : la borne de la révision en est tirée.
 *   L'enregistrement vérifie que la prévision contient les changements.
 */
internal class ChangeTracker private constructor(private val before: Map<COSObjectKey, ByteArray>) {

    /**
     * Ce que font écrire les objets numérotés de [after], le graphe du document modifié, changés depuis l'empreinte ;
     * pose les drapeaux de PdfBox pour que chacun soit écrit, et une seule fois. [checkpoint] à chaque objet empreint, et
     * à chaque morceau d'un flux lu.
     */
    fun changes(after: ObjectGraph, checkpoint: () -> Unit): Changes {
        val digests = CanonicalForm(after, checkpoint).digests()
        val changed = digests.filter { (key, digest) -> !digest.contentEquals(before[key]) }.keys
        return carried(after, changed).also { flagOnly(after, it.flagged) }
    }

    companion object {
        /**
         * L'empreinte de chaque objet numéroté de [graph]. [checkpoint] est appelé à chaque objet, un gros document en
         * comptant des centaines de milliers, et à chaque morceau d'un flux, qui se lit en entier.
         */
        fun snapshot(graph: ObjectGraph, checkpoint: () -> Unit): ChangeTracker =
            ChangeTracker(CanonicalForm(graph, checkpoint).digests())

        /** Ce que feraient écrire les objets que l'outil annonce, par leurs porteurs dans [graph] (le document d'avant). */
        fun predicted(graph: ObjectGraph): Changes = carried(graph, graph.carriers)

        /** La règle : ce que [keys], des objets numérotés de [graph] à écrire, font passer et marquer. */
        private fun carried(graph: ObjectGraph, keys: Set<COSObjectKey>): Changes {
            val dictionaries = orderedIdentitySet<COSDictionary>()
            val flagged = HashSet<COSObjectKey>()
            for (key in keys.sorted()) {
                val dictionary = graph.dictionary(key)
                if (dictionary != null) {
                    dictionaries += dictionary
                } else {
                    val path = graph.pathFromDictionaries(key)
                    dictionaries += path.dictionaries
                    flagged += key
                    flagged += path.between
                }
            }
            return Changes(keys, dictionaries, flagged)
        }

        /**
         * Lève ou pose le drapeau `needToBeUpdated` de chaque objet numéroté de [graph], sur l'objet et sur son porteur
         * `COSObject` (par lequel on l'atteint) : posé pour [keys] seulement.
         */
        private fun flagOnly(graph: ObjectGraph, keys: Set<COSObjectKey>) = graph.numbered.forEach { (key, holder) ->
            val flag = key in keys
            holder.isNeedToBeUpdated = flag
            (holder.getObject() as? COSUpdateInfo)?.isNeedToBeUpdated = flag
        }
    }
}

/**
 * La forme canonique des objets numérotés d'un document, et leur empreinte. Clés de dictionnaire triées ; une
 * référence écrite par son numéro, qu'elle soit un `COSObject` ou un dictionnaire numéroté posé directement (PdfBox
 * écrit l'un et l'autre en référence, `COSWriter.visitFromDictionary`) ; tout le reste écrit en entier, un flux par
 * son dictionnaire et ses octets bruts, une feuille par les octets que `COSWriter` en écrit ; un cycle entre objets
 * sans numéro, par sa profondeur. Elle descend dans les objets par récursion, comme `COSWriter` : une imbrication qui
 * la déborderait déborderait aussi l'écriture ([WrittenSize]).
 */
private class CanonicalForm(private val graph: ObjectGraph, private val checkpoint: () -> Unit) {

    fun digests(): Map<COSObjectKey, ByteArray> = graph.numbered.mapValues { (_, holder) ->
        checkpoint()
        MessageDigest.getInstance(SHA_256).also { Encoder(it).inline(holder.getObject()) }.digest()
    }

    private inner class Encoder(private val digest: MessageDigest) {

        /** Les objets sans numéro en cours d'écriture, et leur profondeur : un cycle s'écrit par elle. */
        private val open = IdentityHashMap<COSBase, Int>()

        /** Les octets de la dernière feuille, dans un tampon réutilisé : un document en compte des millions. */
        private val written = LeafBytes()

        fun write(value: COSBase?) {
            val numbered = (value as? COSDictionary)?.let(graph::keyOf)
            when {
                value == null || value is COSNull -> tag(NULL)
                value is COSObject -> reference(COSObjectKey(value))
                numbered != null -> reference(numbered)
                else -> inline(value)
            }
        }

        fun inline(value: COSBase) {
            open[value]?.let { depth ->
                tag(CYCLE)
                integer(depth.toLong())
                return
            }
            open[value] = open.size
            when (value) {
                is COSStream -> {
                    tag(STREAM)
                    entries(value)
                    content(value)
                }
                is COSDictionary -> {
                    tag(DICTIONARY)
                    entries(value)
                }
                is COSArray -> {
                    tag(ARRAY)
                    integer(value.size().toLong())
                    for (index in 0 until value.size()) write(value.get(index))
                }
                else -> leaf(value)
            }
            open.remove(value)
        }

        private fun entries(dictionary: COSDictionary) {
            val keys = dictionary.keySet().sortedBy { it.name }
            integer(keys.size.toLong())
            keys.forEach { name ->
                leaf(name)
                write(dictionary.getItem(name))
            }
        }

        /**
         * Une feuille par les octets que `COSWriter` en écrit ([writeLeaf]) : ce qui s'écrit autrement change le fichier,
         * même quand la valeur lue reste la même (un réel ne garde pas sa valeur en `float`, mais son texte) ; ce qui
         * s'écrit pareil ne le change pas. Les feuilles ne s'écrivent pas pareil d'une sorte à l'autre (un nom commence
         * par `/`, une chaîne par `(` ou `<`), sauf un entier et un réel au même texte : le même fichier.
         */
        private fun leaf(value: COSBase) {
            written.reset()
            writeLeaf(value, written)
            tag(LEAF)
            integer(written.size().toLong())
            written.digestInto(digest)
        }

        private fun reference(key: COSObjectKey) {
            tag(REFERENCE)
            integer(key.number)
            integer(key.generation.toLong())
        }

        /**
         * Les octets bruts d'un flux, lus par morceaux : un flux peut faire la taille du document, et le tas de `:pdf`
         * est borné (le prototype les lisait d'un bloc). Chaque morceau est un point d'annulation : un seul flux peut
         * peser des centaines de mégaoctets. Leur nombre et leur propre empreinte entrent dans celle de l'objet, comme
         * [leaf] y fait entrer un nombre et des octets : la forme reste sans ambiguïté.
         */
        private fun content(stream: COSStream) {
            val content = MessageDigest.getInstance(SHA_256)
            var count = 0L
            stream.createRawInputStream().use { input ->
                val buffer = ByteArray(CHUNK_BYTES)
                var read = input.read(buffer)
                while (read >= 0) {
                    checkpoint()
                    content.update(buffer, 0, read)
                    count += read
                    read = input.read(buffer)
                }
            }
            integer(count)
            digest.update(content.digest())
        }

        private fun tag(value: Int) = digest.update(value.toByte())

        private fun integer(value: Long) = digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(value).array())
    }

    /** Un tampon qui se vide sans rendre sa mémoire, et se lit sans copie. */
    private class LeafBytes : ByteArrayOutputStream() {
        fun digestInto(digest: MessageDigest) = digest.update(buf, 0, count)
    }

    private companion object {
        const val NULL = 0
        const val REFERENCE = 1
        const val CYCLE = 2
        const val STREAM = 3
        const val DICTIONARY = 4
        const val ARRAY = 5
        const val LEAF = 6
        const val SHA_256 = "SHA-256"

        /** Lecture d'un flux par morceaux de 64 Kio. */
        const val CHUNK_BYTES = 64 * 1024
    }
}
