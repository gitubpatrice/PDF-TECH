package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.cos.COSUpdateInfo
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap

/** Ce qu'une modification a changé : les objets numérotés, et les dictionnaires à passer à `saveIncremental`. */
internal class Changes(val keys: Set<COSObjectKey>, val dictionaries: Set<COSDictionary>)

/**
 * Les objets numérotés qu'une modification a changés, pour un ajout incrémental.
 *
 * Ce que PdfBox écrit en incrémental (`COSWriter`, PdfBox-Android 2.0.27, relu par `javap`) : chaque dictionnaire
 * qu'on lui passe, d'office ; puis, parmi les objets existants que désigne un objet écrit, ceux qui sont marqués
 * `needToBeUpdated` (sur l'objet ou sur sa référence). Un objet existant changé, ni passé ni marqué, disparaît sans
 * erreur. Un dictionnaire passé ET marqué est écrit deux fois, dès qu'un objet écrit le désigne : le constructeur met
 * l'ensemble dans sa file sans le noter comme prévu (vu sur l'appareil : un objet deux fois dans la même table, que
 * pyHanko refuse de lire). D'où la règle : un dictionnaire changé est passé, sans drapeau ; un autre objet changé (un
 * tableau, qu'on ne peut pas passer) est marqué, avec les objets qui mènent à lui, et les dictionnaires qui le
 * désignent sont passés ; tout autre drapeau est levé, y compris ceux que PdfBox aurait posés.
 *
 * Plutôt que de compter sur chaque modification pour nommer ce qu'elle touche, une empreinte de chaque objet
 * numéroté est prise avant ([snapshot]) et comparée après ([changes]). L'empreinte est un SHA-256 du contenu sous une
 * forme canonique ([CanonicalForm]) : un objet neuf rattaché à un objet numéroté change l'empreinte de celui-ci, qui
 * sera donc écrit, et PdfBox écrit l'objet neuf avec lui.
 */
internal class ChangeTracker private constructor(private val before: Map<COSObjectKey, ByteArray>) {

    /**
     * Les objets numérotés de [objects] changés depuis l'empreinte ; pose les drapeaux de PdfBox pour que chacun soit
     * écrit, et une seule fois. [checkpoint] est appelé à chaque objet empreint.
     */
    fun changes(objects: Collection<COSObject>, checkpoint: () -> Unit): Changes {
        val form = CanonicalForm(objects, checkpoint)
        val after = form.digests()
        val changed = after.filter { (key, digest) -> !digest.contentEquals(before[key]) }.keys
        val dictionaries = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        val flagged = HashSet<COSObjectKey>()
        for (key in changed) {
            val dictionary = form.dictionary(key)
            if (dictionary != null) {
                dictionaries += dictionary
            } else {
                val path = form.pathFromDictionaries(key)
                dictionaries += path.dictionaries
                flagged += key
                flagged += path.between
            }
        }
        form.flagOnly(flagged)
        return Changes(changed, dictionaries)
    }

    companion object {
        /**
         * L'empreinte de chaque objet numéroté de [objects] (le dépôt d'objets du document chargé). [checkpoint] est
         * appelé à chaque objet : un gros document en compte des centaines de milliers, et ses flux se lisent en entier.
         */
        fun snapshot(objects: Collection<COSObject>, checkpoint: () -> Unit): ChangeTracker =
            ChangeTracker(CanonicalForm(objects, checkpoint).digests())
    }
}

/**
 * La forme canonique des objets numérotés d'un document, et leur empreinte. Clés de dictionnaire triées ; une
 * référence écrite par son numéro, qu'elle soit un `COSObject` ou un dictionnaire numéroté posé directement (PdfBox
 * écrit l'un et l'autre en référence, `COSWriter.visitFromDictionary`) ; tout le reste écrit en entier, un flux par
 * son dictionnaire et ses octets bruts ; un cycle entre objets sans numéro, par sa profondeur.
 */
private class CanonicalForm(objects: Collection<COSObject>, private val checkpoint: () -> Unit) {

    private val numbered: Map<COSObjectKey, COSObject> =
        objects.filter { it.getObject() != null }.associateBy(::COSObjectKey)

    /** Le numéro de chaque dictionnaire numéroté, par identité (c'est ainsi que PdfBox les retrouve). */
    private val keyOf = IdentityHashMap<COSBase, COSObjectKey>().apply {
        numbered.forEach { (key, holder) -> (holder.getObject() as? COSDictionary)?.let { put(it, key) } }
    }

    /** Pour chaque objet numéroté, ceux dont la forme canonique le désigne ; rempli par [digests]. */
    private val referencedBy = HashMap<COSObjectKey, MutableSet<COSObjectKey>>()

    fun digests(): Map<COSObjectKey, ByteArray> = numbered.mapValues { (key, holder) ->
        checkpoint()
        MessageDigest.getInstance(SHA_256).also { Encoder(it, key).inline(holder.getObject()) }.digest()
    }

    fun dictionary(key: COSObjectKey): COSDictionary? = numbered[key]?.getObject() as? COSDictionary

    /**
     * Lève ou pose le drapeau `needToBeUpdated` de chaque objet numéroté, sur l'objet et sur son porteur `COSObject`
     * (par lequel on l'atteint) : posé pour [keys] seulement.
     */
    fun flagOnly(keys: Set<COSObjectKey>) = numbered.forEach { (key, holder) ->
        val flag = key in keys
        holder.isNeedToBeUpdated = flag
        (holder.getObject() as? COSUpdateInfo)?.isNeedToBeUpdated = flag
    }

    /**
     * Ce qui mène PdfBox jusqu'à [key], qui n'est pas un dictionnaire : les dictionnaires numérotés qui le désignent,
     * en remontant les objets numérotés qui n'en sont pas (un tableau `/Annots` numéroté, par exemple), et ces
     * objets-là. PdfBox n'écrit un tel objet que s'il l'atteint depuis un objet écrit.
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

    private inner class Encoder(private val digest: MessageDigest, private val owner: COSObjectKey) {

        /** Les objets sans numéro en cours d'écriture, et leur profondeur : un cycle s'écrit par elle. */
        private val open = IdentityHashMap<COSBase, Int>()

        fun write(value: COSBase?) {
            when {
                value == null || value is COSNull -> tag(NULL)
                value is COSObject -> reference(COSObjectKey(value))
                keyOf.containsKey(value) -> reference(keyOf.getValue(value))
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
                is COSName -> text(NAME, value.name)
                is COSString -> {
                    tag(STRING)
                    bytes(value.bytes)
                }
                is COSInteger -> {
                    tag(INTEGER)
                    integer(value.longValue())
                }
                is COSFloat -> text(FLOAT, value.floatValue().toString())
                is COSBoolean -> {
                    tag(BOOLEAN)
                    tag(if (value.value) 1 else 0)
                }
                else -> error("objet COS inattendu : ${value.javaClass.name}")
            }
            open.remove(value)
        }

        private fun entries(dictionary: COSDictionary) {
            val keys = dictionary.keySet().sortedBy { it.name }
            integer(keys.size.toLong())
            keys.forEach { name ->
                text(NAME, name.name)
                write(dictionary.getItem(name))
            }
        }

        private fun reference(key: COSObjectKey) {
            referencedBy.getOrPut(key) { HashSet() }.add(owner)
            tag(REFERENCE)
            integer(key.number)
            integer(key.generation.toLong())
        }

        /**
         * Les octets bruts d'un flux, lus par morceaux : un flux peut faire la taille du document, et le tas de `:pdf`
         * est borné (le prototype les lisait d'un bloc). Leur nombre et leur propre empreinte entrent dans celle de
         * l'objet, comme [bytes] y fait entrer un nombre et des octets : la forme reste sans ambiguïté.
         */
        private fun content(stream: COSStream) {
            val content = MessageDigest.getInstance(SHA_256)
            var count = 0L
            stream.createRawInputStream().use { input ->
                val buffer = ByteArray(CHUNK_BYTES)
                var read = input.read(buffer)
                while (read >= 0) {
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

        private fun bytes(value: ByteArray) {
            integer(value.size.toLong())
            digest.update(value)
        }

        private fun text(kind: Int, value: String) {
            tag(kind)
            bytes(value.toByteArray(Charsets.UTF_8))
        }
    }

    private companion object {
        const val NULL = 0
        const val REFERENCE = 1
        const val CYCLE = 2
        const val STREAM = 3
        const val DICTIONARY = 4
        const val ARRAY = 5
        const val NAME = 6
        const val STRING = 7
        const val INTEGER = 8
        const val FLOAT = 9
        const val BOOLEAN = 10
        const val SHA_256 = "SHA-256"

        /** Lecture d'un flux par morceaux de 64 Kio. */
        const val CHUNK_BYTES = 64 * 1024
    }
}
