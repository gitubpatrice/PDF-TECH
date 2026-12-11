package com.pdftech.pdf_tech.engine.document

/**
 * Les entrées d'une section de références croisées, telles qu'une lecture les donne, une à une
 * ([PdfScanner.tableEntries], [XrefStreamEntries]).
 */
internal interface XrefEntries {
    /** Faux : le compte est fait, la lecture s'arrête. */
    val wantsMore: Boolean

    /** L'objet [number] est écrit dans le fichier, à la position [offset] (une entrée de type 1). */
    fun filed(number: Long, offset: Long)

    /** L'objet [number] est un membre du flux d'objets de numéro [stream] (de type 2 ou plus). */
    fun stored(number: Long, stream: Long)

    /** L'entrée [number] est libre (de type 0). */
    fun free(number: Long)
}

/**
 * Ce que la passe d'avant PdfBox compte d'un PDF (R-13, D-060, décision 3, phase 2) : de quoi le refuser avant de
 * l'analyser. Elle suit la chaîne de [StructureCheck.chain] et compte, comme PdfBox les lit, les entrées en usage de
 * chaque section, puis la somme des `/N` des flux d'objets que désignent les entrées de type 2 :
 * `PDFObjectStreamParser` crée un objet par entrée de l'index d'un flux, que la table le cite ou non (bytecode de
 * PdfBox-Android 2.0.27, relu par `javap`).
 *
 * Une chaîne que la passe ne suit pas jusqu'au bout (cassée, ou un flux de références qu'elle ne décode pas) n'a pas de
 * compte sûr. Ne comptent alors que le `/Size` de la dernière section, s'il se lit, et les entrées déjà lues. Un `/N`
 * qui n'est pas un entier direct compte 0. Un fichier hostile peut toujours se faire reconstruire par PdfBox, que la
 * passe ne suit pas : une chaîne cassée, ou un seul décalage d'objet faux dans une chaîne suivie (`checkXrefOffsets`
 * lance alors la recherche brute, qui décode tous les `/ObjStm` du fichier). La passe borne les gros fichiers honnêtes,
 * et la défense contre les autres reste l'isolement de `:pdf` (D-057, point 10 ; D-060, F1 à F4).
 *
 * @property objects les objets que PdfBox peut créer en analysant le fichier, au plus : le plus grand du `/Size` de la
 *   dernière section, des entrées en usage de toute la chaîne, et de la somme des `/N`. Les entrées s'additionnent
 *   d'une section à l'autre, un objet redéfini compté autant de fois : `XrefTrailerResolver` garde la table de chaque
 *   section (`bytePosToXrefMap`) jusqu'à les avoir réunies. Au-delà du seuil donné à [of], la passe s'arrête, et ce
 *   nombre le dépasse.
 * @property namesEncryption une section de la chaîne nomme `/Encrypt` : PdfBox réunit les trailers de toute la chaîne
 *   dans celui qu'il lit (`XrefTrailerResolver`). Nul si la chaîne ne se suit pas jusqu'au bout.
 * @property filed les entrées de type 1 de toute la chaîne (une entrée `n` d'une table classique compte), additionnées
 *   comme les autres : au plus les objets écrits dans le fichier, dont les flux (D-060, décision 4). Nul si la chaîne
 *   ne se suit pas jusqu'au bout ; au-delà du seuil, ce qui a été lu.
 * @property decodesTooMuch les flux de références de la chaîne se décodent, ensemble, au-delà de la borne donnée à [of] :
 *   la passe s'est arrêtée là. PdfBox décode chaque flux de références entier dans sa mémoire de travail, un à la fois
 *   (`COSInputStream.create` dans `PDFXrefStreamParser.<init>`, puis `COSStream.close`), et au-delà de `/Index` : ce que
 *   la passe en lit est une borne basse de ce qu'il en décode.
 */
internal class ObjectCount private constructor(
    val objects: Long,
    val namesEncryption: Boolean?,
    val filed: Long?,
    val decodesTooMuch: Boolean,
) {
    companion object {
        /**
         * Compte les objets de [source], jusqu'à dépasser [enough], sans décoder des flux de références de sa chaîne
         * plus de [decodedBytes] octets en tout. [checkpoint] toutes les [CHECKPOINT_ENTRIES] entrées lues ; les
         * lectures de [source] ont les leurs.
         *
         * @throws java.io.IOException les octets de [source] ne se lisent pas.
         */
        fun of(source: ByteSource, enough: Long, decodedBytes: Long, checkpoint: () -> Unit): ObjectCount {
            val chain = StructureCheck.chain(source)
            val tally = Tally(enough, decodedBytes, checkpoint)
            val read = chain.sound && chain.sections.all { tally.read(source, it) }
            val inStreams = if (read && tally.wantsMore) tally.streamMembers(source) else 0
            val size = (chain.sections.firstOrNull()?.dictionary?.get(SIZE) as? PdfValue.Integer)?.value ?: 0
            val encryption = chain.sections.any { ENCRYPT in it.dictionary }.takeIf { chain.sound }
            val filed = tally.filed.takeIf { read }
            return ObjectCount(maxOf(size, tally.inUse, inStreams), encryption, filed, tally.decodesTooMuch)
        }

        private const val SIZE = "Size"
        private const val ENCRYPT = "Encrypt"
    }
}

/**
 * Le compte des entrées d'une chaîne, section après section, qui s'arrête dès qu'il dépasse [enough] : c'est un refus,
 * de toute façon. Ses flux de références ne se décodent pas, ensemble, au-delà de [decodedBytes]. Il garde de quoi
 * trouver les flux d'objets : la position de chaque objet écrit, dans l'ordre de la chaîne, et le numéro de chaque flux
 * que désigne une entrée de type 2 (une fois de suite, les membres d'un flux se suivant).
 */
private class Tally(
    private val enough: Long,
    private val decodedBytes: Long,
    private val checkpoint: () -> Unit,
) : XrefEntries {
    /** Ce qui reste à décoder de [decodedBytes] : une borne pour toute la chaîne (D-060, F3). */
    private val decoding = DecodingBudget(decodedBytes)

    var inUse = 0L
        private set

    /** Les flux de références lus ont franchi la borne de [decoding] ; la lecture s'est arrêtée là. */
    var decodesTooMuch = false
        private set

    private var read = 0L
    private val filedNumbers = LongList()
    private val filedOffsets = LongList()
    private val streams = LongList()

    /** Les entrées de type 1 lues. */
    val filed: Long get() = filedNumbers.size.toLong()

    override val wantsMore: Boolean get() = inUse <= enough

    override fun filed(number: Long, offset: Long) {
        entry(inUse = true)
        filedNumbers.add(number)
        filedOffsets.add(offset)
    }

    override fun stored(number: Long, stream: Long) {
        entry(inUse = true)
        if (streams.size == 0 || streams.last() != stream) streams.add(stream)
    }

    override fun free(number: Long) = entry(inUse = false)

    private fun entry(inUse: Boolean) {
        if (inUse) this.inUse++
        if (++read % CHECKPOINT_ENTRIES == 0L) checkpoint()
    }

    /**
     * Lit les entrées de [section] ; faux si la passe ne la suit pas, ou si elle se décode au-delà de ce qui reste à
     * [decoding]. Rien à lire une fois le compte fait.
     */
    fun read(source: ByteSource, section: XrefSection): Boolean {
        val entries = section.entries
        return when {
            !wantsMore -> true
            entries == null -> false
            section.isStream -> when (XrefStreamEntries.read(source, section.dictionary, entries, this, decoding)) {
                XrefReading.READ -> true
                XrefReading.NOT_FOLLOWED -> false
                XrefReading.DECODES_TOO_MUCH -> {
                    decodesTooMuch = true
                    false
                }
            }
            else -> PdfScanner(source, entries).tableEntries(this)
        }
    }

    /**
     * La somme des `/N` des flux d'objets désignés, chacun une fois, lu à la position de la première entrée de type 1 de
     * son numéro dans l'ordre de la chaîne ; elle s'arrête dès qu'elle dépasse [enough].
     */
    fun streamMembers(source: ByteSource): Long {
        val numbers = streams.sortedDistinct()
        val offsets = LongArray(numbers.size) { NOT_FILED }
        for (each in 0 until filedNumbers.size) {
            val at = numbers.binarySearch(filedNumbers[each])
            if (at >= 0 && offsets[at] == NOT_FILED) offsets[at] = filedOffsets[each]
        }
        var members = 0L
        for (offset in offsets) {
            if (members > enough) break
            if (offset != NOT_FILED) members += declaredMembers(source, offset)
        }
        return members
    }

    /**
     * Le `/N` de l'objet en [offset], tel que PdfBox le prend : un `int` (`getInt`), et 0 s'il est négatif, PdfBox
     * refusant alors le flux. 0 aussi si ce n'est pas un objet ou un entier direct.
     */
    private fun declaredMembers(source: ByteSource, offset: Long): Long {
        val scanner = PdfScanner(source, offset)
        scanner.skipBlanks(comments = false)
        val dictionary = if (scanner.objectHeader()) scanner.apply { skipBlanks() }.dictionary() else null
        val declared = dictionary?.get(N) as? PdfValue.Integer
        return declared?.value?.toInt()?.coerceAtLeast(0)?.toLong() ?: 0
    }

    private companion object {
        const val N = "N"
        const val NOT_FILED = -1L
    }
}

/** Des `Long` sans boîte, ajoutés au bout : la passe en garde autant qu'elle compte d'entrées, au plus son seuil. */
private class LongList {
    private var items = LongArray(INITIAL_CAPACITY)

    var size = 0
        private set

    operator fun get(index: Int): Long = items[index]

    fun last(): Long = items[size - 1]

    fun add(value: Long) {
        if (size == items.size) items = items.copyOf(size * 2)
        items[size++] = value
    }

    /** Ses valeurs, triées, chacune une fois. */
    fun sortedDistinct(): LongArray {
        val sorted = items.copyOf(size).apply { sort() }
        var distinct = 0
        for (value in sorted) if (distinct == 0 || sorted[distinct - 1] != value) sorted[distinct++] = value
        return sorted.copyOf(distinct)
    }

    private companion object {
        const val INITIAL_CAPACITY = 64
    }
}

/** Les entrées lues entre deux points d'annulation : quelques millisecondes. */
private const val CHECKPOINT_ENTRIES = 4096L
