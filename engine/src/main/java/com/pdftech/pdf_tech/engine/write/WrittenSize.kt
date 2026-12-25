package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.document.identitySet
import com.pdftech.pdf_tech.engine.document.plusSaturated
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import java.io.OutputStream
import java.util.IdentityHashMap

/**
 * Ce que `COSWriter` de PdfBox-Android 2.0.27 écrira d'un document, majoré sans rien écrire (R-20, D-057, D-060) : sa
 * réécriture complète ([ofFullSave]), ou la révision d'un ajout incrémental ([ofRevision]). La borne suit ses choix,
 * relus par `javap` (`visitFromDictionary`, `visitFromArray`, `addObjectToWrite`, `doWriteObject`, `visitFromStream`,
 * `COSObject.accept`), objet par objet. En réécriture complète :
 * - un dictionnaire désigné par une référence, un flux compris, s'écrit une fois, en objet ;
 * - un objet désigné qui n'est pas un dictionnaire s'écrit **en ligne, à chaque endroit qui le désigne**, sauf quand
 *   PdfBox chiffre : un tableau désigné cent fois s'écrit cent fois ;
 * - une référence ne désigne jamais une référence : le parseur ne lit de référence que dans un dictionnaire ou un
 *   tableau (`BaseParser.parseCOSDictionaryValue`, `parseCOSArray`) ; `parseDirObject`, qui lit un objet entier comme
 *   un membre d'un flux d'objets, lit `5 0 R` comme l'entier 5. Une référence se suit donc d'un pas ;
 * - un dictionnaire que le parseur n'a pas marqué direct, celui d'un tableau (seules les valeurs d'un dictionnaire le
 *   sont, `BaseParser.parseCOSDictionaryNameValuePair`), s'écrit à part, en objet neuf : les `/K` d'un PDF balisé en
 *   portent des milliers ;
 * - seul s'écrit ce que le trailer atteint (`/Root`, `/Info`, `/Encrypt`) : les flux d'objets, que le parseur a
 *   ouverts, ne s'écrivent pas, et leurs membres s'écrivent chacun en objet.
 *
 * Une révision garde toutes ses références, et n'écrit de l'existant que ce qu'on lui passe, ce qui n'a pas de clé et
 * ce qui est marqué ([ofRevision]).
 *
 * Une feuille compte sa longueur exacte ([writeLeaf]) ; chiffrée, une chaîne compte son pire cas, AES puis
 * l'hexadécimal ; un flux compte ses données brutes, celles que `visitFromStream` recopie, et non son `/Length`
 * ([rawBytes]), plus ce qu'AES y ajoute. Les marges par objet, référence ou conteneur prennent les nombres au plus
 * longs.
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
    /** En révision, ce que `COSWriter` garde de l'existant ; nul en réécriture complète, où tout s'écrit. */
    private val existing: Existing?,
    /** Ce que chaque objet écrit ajoute à ses octets : son en-tête, sa fin, ses entrées de table. */
    private val objectBytes: Long,
    private val checkpoint: () -> Unit,
    /** Au-delà, la mesure s'arrête : le reste n'y changerait rien. */
    private val ceiling: Long = Long.MAX_VALUE,
) {
    /** `COSWriter` garde toutes les références : dans une révision, et quand il chiffre. */
    private val keepsReferences = existing != null || encrypts

    /** Ce qu'AES ajoute à un flux chiffré. */
    private val streamCipherBytes = if (encrypts) CIPHER_BYTES else 0L

    /** Les objets à écrire, chacun une fois, par identité, comme la file de `COSWriter`. */
    private val pending = ArrayDeque<COSBase>()
    private val queued = identitySet<COSBase>()

    /** La taille en ligne de chaque objet désigné déjà mesuré, et ceux en cours de mesure. */
    private val inlined = IdentityHashMap<COSBase, Long>()
    private val inlining = identitySet<COSBase>()

    /** [roots], puis ce qu'ils font écrire, jusqu'au dernier objet ou au-delà de [ceiling] : leurs octets. */
    private fun objects(roots: List<COSBase>): Long {
        roots.forEach(::queue)
        var total = 0L
        while (pending.isNotEmpty() && total <= ceiling) {
            total = total plusSaturated objectBytes plusSaturated bytes(resolved(pending.removeFirst()))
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
            dictionaryBytes(base) plusSaturated STREAM_BYTES plusSaturated rawBytes(base) plusSaturated streamCipherBytes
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

    /**
     * Une valeur d'un dictionnaire ou d'un tableau : un dictionnaire qui n'est pas direct s'écrit par une référence, et
     * à part s'il [writes].
     */
    private fun nested(value: COSBase?): Long {
        checkpoint()
        if (value is COSDictionary && !value.isDirect) {
            if (writes(value)) queue(value)
            return REFERENCE_BYTES
        }
        return bytes(value)
    }

    /**
     * Une référence : gardée, et ce qu'elle désigne écrit à part s'il [writes] ; ou remplacée par ce qu'elle désigne,
     * en ligne. Une révision, ou une écriture qui chiffre, garde toutes les références.
     */
    private fun referenced(reference: COSObject): Long {
        val target = reference.`object`
        if (keepsReferences || target is COSDictionary || target == null) {
            // Une référence vide s'écrit aussi, en objet `null` : la file de COSWriter la garde par elle-même.
            if (writes(reference)) queue(target ?: reference)
            return REFERENCE_BYTES
        }
        return inlined[target] ?: inline(target)
    }

    /**
     * Si `COSWriter` écrit [base], qu'un objet écrit désigne (`addObjectToWrite`) : en réécriture complète, toujours ;
     * en révision, s'il n'a pas de clé, ou s'il est marqué.
     */
    private fun writes(base: COSBase): Boolean {
        val kept = existing
        val target = resolved(base)
        if (kept == null || target == null) return true
        val key = if (base is COSObject) COSObjectKey(base) else kept.graph.keyOf(base)
        return !kept.graph.hasKey(target) || (key != null && key in kept.flagged)
    }

    private fun inline(target: COSBase): Long {
        if (!inlining.add(target)) return REFERENCE_BYTES
        val size = bytes(target)
        inlining.remove(target)
        inlined[target] = size
        return size
    }

    /** La longueur exacte de [leaf], écrite comme `COSWriter` l'écrit ([writeLeaf]), dans un flux qui ne garde rien. */
    private fun exact(leaf: COSBase): Long = CountingStream().also { writeLeaf(leaf, it) }.count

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

    /** Ce qu'une révision garde de l'existant : ce qui a une clé dans [graph], sauf ce qui est dans [flagged]. */
    private class Existing(val graph: ObjectGraph, val flagged: Set<COSObjectKey>)

    companion object {
        /**
         * La réécriture complète de [document] par `PDDocument.save` : l'en-tête, les objets que `COSWriter` atteint du
         * trailer, le trailer et la table ; [encrypts] si l'écriture chiffre (un document chiffré se rechiffre).
         * [checkpoint] à chaque valeur, donc aussi à chaque objet, que seule une valeur met en file (hors les racines).
         * Les objets mis en file sont ceux qu'il écrira : la progression de l'écriture les compte (D-060, décision 8).
         *
         * Dès que la borne dépasse [ceiling], la mesure s'arrête, sans parcourir le reste : elle dit qu'il est dépassé, et ne
         * compte plus rien d'autre. Un document qui en désigne un autre, bien plus gros, se refuse ainsi à son plafond (le
         * calque des annotations, D-062, D.4).
         */
        fun ofFullSave(
            document: COSDocument,
            encrypts: Boolean,
            ceiling: Long = Long.MAX_VALUE,
            checkpoint: () -> Unit,
        ): FullSaveSize {
            val size = WrittenSize(encrypts, existing = null, OBJECT_BYTES, checkpoint, ceiling)
            val trailer = document.trailer
            // Mesuré d'abord : ce qu'il désigne entre dans la file avant les racines, que COSWriter y met de même.
            val trailerBytes = size.dictionaryBytes(trailer)
            val roots = ROOTS.mapNotNull(trailer::getCOSDictionary)
            val body = size.objects(roots)
            val bytes = HEADER_BYTES plusSaturated body plusSaturated trailerBytes plusSaturated TRAILER_BYTES
            return FullSaveSize(bytes, objects = size.queued.size.toLong())
        }

        /**
         * La révision qu'ajoute `IncrementalWriter` à [document] quand on lui passe les dictionnaires de [carried] et
         * qu'il trouve marqués ses objets [Changes.flagged] (D-060, décision 7), [graph] étant celui de [document] :
         * ces dictionnaires, ce qu'ils font écrire, le catalogue, `/Info` et `/Encrypt` s'ils n'ont pas de clé, les
         * tables et les trailers. Mesurée tel qu'est [document], avant la modification : ce que la modification y
         * ajoute, l'outil le dit à part ([Revision.addedBytes]). [encrypts] si l'entrée est chiffrée : la révision
         * l'est aussi. [checkpoint] à chaque valeur.
         *
         * Ce que `COSWriter` fait d'une révision (`incrementalUpdate`), et que la borne suit :
         * - une référence reste une référence. Ce qu'elle désigne ne s'écrit que s'il n'a pas de clé ou s'il est
         *   marqué : une référence vers un nombre s'écrit donc en objet neuf ;
         * - un dictionnaire qui n'est pas direct (celui d'un tableau) : une référence, et un objet neuf s'il n'a pas de
         *   clé ;
         * - une section de table par objet, les numéros d'une révision étant épars. Un fichier hybride (`/XRefStm`)
         *   reçoit deux tables, en flux puis classique (`doWriteXRefInc`), chacune avec son trailer ;
         * - le trailer, une fois par table, avec le `/ID` que la révision écrit ([IncrementalWriter.revisionId]) :
         *   `/Prev`, `/Size`, l'entrée de la table en flux et la fin de ligne qui ouvre la révision tiennent dans sa
         *   marge.
         */
        fun ofRevision(
            document: COSDocument,
            graph: ObjectGraph,
            carried: Changes,
            encrypts: Boolean,
            checkpoint: () -> Unit,
        ): Long {
            val trailer = document.trailer
            val tables = if (trailer.getLong(COSName.XREF_STM) == -1L) 1 else 2
            val objectBytes = OBJECT_BYTES + (tables - 1) * TABLE_BYTES
            val size = WrittenSize(encrypts, Existing(graph, carried.flagged), objectBytes, checkpoint)
            val roots = carried.dictionaries.toList() + ROOTS.mapNotNull(trailer::getCOSDictionary).filter(size::writes)
            val body = size.objects(roots)
            // Mesuré après le corps, que COSWriter a fini d'écrire : ce que le trailer désigne y reste une référence.
            val written = COSDictionary(trailer).apply { setItem(COSName.ID, IncrementalWriter.revisionId(document)) }
            val table = size.dictionaryBytes(written) plusSaturated TRAILER_BYTES plusSaturated OBJECT_BYTES
            return (1..tables).fold(body) { total, _ -> total plusSaturated table }
        }

        /** Les entrées du trailer d'où `COSWriter.doWriteBody` part. */
        private val ROOTS = listOf(COSName.ROOT, COSName.INFO, COSName.ENCRYPT)

        /** Ce que `COSWriter` écrit pour [base] mis en file : ce que désigne une référence (`COSObject.accept`), nul
         * pour une référence vide ; [base] lui-même sinon. */
        private fun resolved(base: COSBase): COSBase? = if (base is COSObject) base.`object` else base

        /**
         * Les octets que `visitFromStream` recopie de [stream] : ses données brutes, et non son `/Length`. Quand la
         * longueur déclarée ne mène pas à `endstream`, le parseur lit jusqu'à lui, puis remet la longueur déclarée
         * (`COSParser.parseCOSStream`, 180 à 192) : un fichier passé en fins de ligne Windows a ses flux binaires plus
         * longs qu'il ne le dit. Le flux brut est un `RandomAccessInputStream`, dont `available()` dit exactement ce qui
         * reste, sans rien lire, jusqu'à `Int.MAX_VALUE` : au-delà, la borne se sature.
         */
        private fun rawBytes(stream: COSStream): Long = stream.createRawInputStream().use { raw ->
            raw.available().let { if (it == Int.MAX_VALUE) Long.MAX_VALUE else it.toLong() }
        }

        /** `N G obj` et sa fin de ligne (35 octets au plus), `endobj` et ses deux fins de ligne (8) ; son entrée dans
         * la table (20), et l'en-tête de la section qui la porte (40 au plus : une révision désigne des objets épars). */
        private const val OBJECT_BYTES = 104L

        /**
         * Ce qu'une seconde table ajoute à chaque objet : son entrée et l'en-tête de sa section, 20 et 40 octets dans une
         * table classique ; dans une table en flux, au plus 11 octets et une paire d'`/Index` de 42.
         */
        private const val TABLE_BYTES = 60L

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

/** Ce qu'écrira au plus une réécriture complète ([WrittenSize.ofFullSave]) : [bytes] octets, en [objects] objets. */
internal class FullSaveSize(val bytes: Long, val objects: Long)
