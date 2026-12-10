package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Ce que `COSWriter` de PdfBox-Android 2.0.27 écrira d'un document, majoré sans rien écrire (R-20, D-057). La borne
 * suit ses choix, relus par `javap` (`visitFromDictionary`, `visitFromArray`, `addObjectToWrite`, `doWriteObject`,
 * `visitFromStream`, `COSObject.accept`), objet par objet :
 * - un dictionnaire désigné par une référence, un flux compris, s'écrit une fois, en objet ;
 * - un objet désigné qui n'est pas un dictionnaire s'écrit **en ligne, à chaque endroit qui le désigne**, sauf quand
 *   PdfBox chiffre : un tableau désigné cent fois s'écrit cent fois. Au bout d'une chaîne de références, le
 *   dictionnaire même s'écrit en ligne ;
 * - un dictionnaire que le parseur n'a pas marqué direct, celui d'un tableau (seules les valeurs d'un dictionnaire le
 *   sont, `BaseParser.parseCOSDictionaryNameValuePair`), s'écrit à part, en objet neuf : les `/K` d'un PDF balisé en
 *   portent des milliers ;
 * - seul s'écrit ce que le trailer atteint (`/Root`, `/Info`, `/Encrypt`) : les flux d'objets, que le parseur a
 *   ouverts, ne s'écrivent pas, et leurs membres s'écrivent chacun en objet.
 *
 * Une feuille compte sa longueur exacte (`writePDF`, `COSWriter.writeString`) ; chiffrée, une chaîne compte son pire
 * cas, AES puis l'hexadécimal ; un flux compte ses données telles quelles (`/Length`, que le parseur règle sur ce qu'il
 * a lu), plus ce qu'AES y ajoute. Les marges par objet, référence ou conteneur prennent les nombres au plus longs.
 *
 * Deux limites, dont l'issue est la même à l'écriture :
 * - des objets écrits en ligne qui se désignent en boucle font descendre `COSWriter` jusqu'au débordement de la pile :
 *   la boucle compte ici pour une référence, et c'est l'écriture qui échoue ;
 * - la borne descend dans les objets comme `COSWriter`, par récursion : une imbrication qui déborde la pile ici, des
 *   milliers de niveaux, la déborderait aussi là-bas ou presque. Aucun PDF réel n'en approche.
 *
 * Les tailles s'additionnent sans déborder : un partage en cascade peut demander plus que tout disque, et le plan
 * refuse alors faute de place. Chaque objet désigné n'est mesuré qu'une fois : la borne reste linéaire.
 */
internal class WrittenSize private constructor(
    /** `COSWriter.willEncrypt` : il chiffre, et garde alors toutes les références. */
    private val encrypts: Boolean,
    private val checkpoint: () -> Unit,
) {
    /** Les objets à écrire, chacun une fois, par identité, comme la file de `COSWriter`. */
    private val pending = ArrayDeque<COSBase>()
    private val queued = identitySet()

    /** La taille en ligne de chaque objet désigné déjà mesuré, et ceux en cours de mesure. */
    private val inlined = IdentityHashMap<COSBase, Long>()
    private val inlining = identitySet()

    /** [roots], puis ce qu'ils font écrire, jusqu'au dernier objet : leurs octets. */
    private fun objects(roots: List<COSBase>): Long {
        roots.forEach(::queue)
        var total = 0L
        while (pending.isNotEmpty()) {
            total = total plusSaturated OBJECT_BYTES plusSaturated bytes(resolved(pending.removeFirst()))
        }
        return total
    }

    private fun queue(base: COSBase) {
        if (queued.add(base)) pending.addLast(base)
    }

    /** [base] tel que `COSWriter` l'écrit là où il est. */
    private fun bytes(base: COSBase?): Long = when (base) {
        null, is COSNull -> NULL_BYTES
        is COSStream ->
            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated base.length plusSaturated cipherBytes()
        is COSDictionary -> dictionaryBytes(base)
        is COSArray -> arrayBytes(base)
        is COSObject -> referenced(base)
        is COSString -> if (encrypts) 2 * (base.bytes.size + CIPHER_BYTES) + HEX_DELIMITER_BYTES else exact(base)
        else -> exact(base)
    }

    private fun dictionaryBytes(dictionary: COSDictionary): Long =
        dictionary.entrySet().fold(DICTIONARY_BYTES) { total, (key, value) ->
            if (value == null) {
                total
            } else {
                total plusSaturated exact(key) plusSaturated SEPARATOR_BYTES plusSaturated nested(value)
            }
        }

    private fun arrayBytes(array: COSArray): Long =
        array.fold(ARRAY_BYTES) { total, item -> total plusSaturated nested(item) plusSaturated SEPARATOR_BYTES }

    /** Une valeur d'un dictionnaire ou d'un tableau : un dictionnaire qui n'est pas direct s'écrit à part. */
    private fun nested(value: COSBase?): Long {
        checkpoint()
        if (value is COSDictionary && !value.isDirect) {
            queue(value)
            return REFERENCE_BYTES
        }
        return bytes(value)
    }

    /** Une référence : gardée, et ce qu'elle désigne écrit à part ; ou remplacée par ce qu'elle désigne, en ligne. */
    private fun referenced(reference: COSObject): Long {
        val target = reference.`object`
        if (encrypts || target is COSDictionary || target == null) {
            // Une référence vide s'écrit aussi, en objet `null` : la file de COSWriter la garde par elle-même.
            queue(target ?: reference)
            return REFERENCE_BYTES
        }
        return inlined[target] ?: inline(target)
    }

    private fun inline(target: COSBase): Long {
        if (!inlining.add(target)) return REFERENCE_BYTES
        val size = bytes(resolved(target))
        inlining.remove(target)
        inlined[target] = size
        return size
    }

    private fun cipherBytes(): Long = if (encrypts) CIPHER_BYTES else 0

    /** La longueur exacte de [leaf], écrite comme `COSWriter` l'écrit, dans un flux qui ne garde rien. */
    private fun exact(leaf: COSBase): Long {
        val counter = CountingStream()
        when (leaf) {
            is COSString -> COSWriter.writeString(leaf, counter)
            is COSName -> leaf.writePDF(counter)
            is COSInteger -> leaf.writePDF(counter)
            is COSFloat -> leaf.writePDF(counter)
            is COSBoolean -> leaf.writePDF(counter)
            else -> error("une valeur que PdfBox 2.0.27 ne produit pas : ${leaf.javaClass.name}")
        }
        return counter.count
    }

    private class CountingStream : OutputStream() {
        var count = 0L
            private set

        override fun write(byte: Int) {
            count++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            count += length
        }
    }

    companion object {
        /**
         * La réécriture complète de [document] par `PDDocument.save` : l'en-tête, les objets que `COSWriter` atteint du
         * trailer, le trailer et la table ; [encrypts] si l'écriture chiffre (un document chiffré se rechiffre).
         * [checkpoint] à chaque valeur, donc aussi à chaque objet, que seule une valeur met en file (hors les racines).
         */
        fun ofFullSave(document: COSDocument, encrypts: Boolean, checkpoint: () -> Unit): Long {
            val size = WrittenSize(encrypts, checkpoint)
            val trailer = document.trailer
            // Mesuré d'abord : ce qu'il désigne entre dans la file avant les racines, que COSWriter y met de même.
            val trailerBytes = size.dictionaryBytes(trailer)
            val roots = ROOTS.mapNotNull(trailer::getCOSDictionary)
            return HEADER_BYTES plusSaturated size.objects(roots) plusSaturated trailerBytes plusSaturated TRAILER_BYTES
        }

        /** Les entrées du trailer d'où `COSWriter.doWriteBody` part. */
        private val ROOTS = listOf(COSName.ROOT, COSName.INFO, COSName.ENCRYPT)

        /**
         * Ce que `COSWriter` écrit pour [base] mis en file : le bout de sa chaîne de références (`COSObject.accept`),
         * `null` au bout d'une chaîne vide ou qui boucle.
         */
        private fun resolved(base: COSBase?): COSBase? {
            if (base !is COSObject) return base
            val seen = identitySet()
            var current: COSBase? = base
            while (current is COSObject && seen.add(current)) current = current.`object`
            // Arrêtée sur une référence déjà vue : la chaîne boucle.
            return current.takeUnless { it is COSObject }
        }

        private fun identitySet(): MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())

        /** `N G obj` et sa fin de ligne (35 octets au plus), `endobj` et ses deux fins de ligne (8) ; son entrée dans
         * la table (20), et l'en-tête de la section qui la porte (40 au plus : une révision désigne des objets épars). */
        private const val OBJECT_BYTES = 104L

        /** `N G R`, le numéro et la génération au plus longs. */
        private const val REFERENCE_BYTES = 32L

        /** `<<`, `>>`, leurs fins de ligne, et une marge. */
        private const val DICTIONARY_BYTES = 8L

        /** `[`, `]`, la fin de ligne, et une marge. */
        private const val ARRAY_BYTES = 4L

        /** L'espace ou la fin de ligne qui suit un mot, et une marge. */
        private const val SEPARATOR_BYTES = 2L

        private const val NULL_BYTES = 4L

        /** `stream`, deux CRLF, `endstream`, une fin de ligne. */
        private const val STREAM_BYTES = 24L

        /** Ce qu'AES ajoute à une chaîne ou à un flux : le vecteur d'initialisation (16 octets), le bourrage (16). */
        private const val CIPHER_BYTES = 32L

        private const val HEX_DELIMITER_BYTES = 2L

        /** `%PDF-1.x`, puis le commentaire binaire. */
        private const val HEADER_BYTES = 32L

        /**
         * `xref`, l'entrée 0, `trailer`, `startxref`, `%%EOF` ; un `/ID` neuf ; et, à un rechiffrement, le
         * dictionnaire neuf d'AES-256, une fois ses chaînes en hexadécimal.
         */
        private const val TRAILER_BYTES = 2_048L
    }
}

/** La somme de deux tailles positives, arrêtée au plus grand `Long` plutôt que de déborder. */
internal infix fun Long.plusSaturated(other: Long): Long =
    if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other
