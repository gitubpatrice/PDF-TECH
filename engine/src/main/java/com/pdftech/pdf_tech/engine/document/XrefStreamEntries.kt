package com.pdftech.pdf_tech.engine.document

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Les entrées d'un flux de références croisées (ISO 32000-1 §7.5.8), lues comme `PDFXrefStreamParser` les lit
 * (PdfBox-Android 2.0.27, relu par `javap`) : une entrée par numéro de `/Index` (par défaut `[0 /Size]`), de largeurs
 * `/W`, jusqu'au bout des numéros ou des données décodées. Un type de largeur nulle vaut 1 ; un type de 2 ou plus est
 * pris pour un membre de flux d'objets. Des données corrompues finissent là où elles cessent de se décoder, comme chez
 * PdfBox, dont le filtre Flate garde ce qu'il a décodé.
 *
 * Il décode ce qu'écrivent les producteurs : aucun filtre, ou un seul `/FlateDecode`, avec ou sans prédicteur PNG, ou
 * TIFF à 8 bits, ses paramètres lus comme PdfBox les lit ([parameters]). Le reste, et des paramètres qu'il ne distingue
 * pas, il ne le suit pas (D-060, décision 3, et R3 de F1 à F4). Il n'en décode pas plus que ce qui reste à la borne de
 * la chaîne ([DecodingBudget]) : un flux d'entrées libres que le Flate fait grandir sans fin, le plafond d'objets ne le
 * borne pas (décision 4).
 */
// ReturnCount : une lecture de syntaxe s'arrête à la première valeur qui ne va pas, par un retour, comme celle de
// `StructureCheck` ; ce que la passe ne suit pas se lit ainsi ligne à ligne.
@Suppress("ReturnCount")
internal object XrefStreamEntries {
    /**
     * Donne à [entries] celles du flux de dictionnaire [dictionary], dont les données commencent en [data] dans
     * [source], sans en décoder plus que ce qui reste à [budget] : ce qu'il en a été, [XrefReading].
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun read(
        source: ByteSource,
        dictionary: Map<String, PdfValue>,
        data: Long,
        entries: XrefEntries,
        budget: DecodingBudget,
    ): XrefReading {
        val widths = integers(dictionary[W])?.takeIf { it.size == FIELDS && it.all { width -> width in 0..MAX_WIDTH } }
            ?: return XrefReading.NOT_FOLLOWED
        val index = when (val declared = dictionary[INDEX]) {
            null -> listOf(0L, (dictionary[SIZE] as? PdfValue.Integer)?.value ?: return XrefReading.NOT_FOLLOWED)
            else -> integers(declared)?.takeIf { it.size % 2 == 0 } ?: return XrefReading.NOT_FOLLOWED
        }
        if (index.any { it < 0 }) return XrefReading.NOT_FOLLOWED
        val length = (dictionary[LENGTH] as? PdfValue.Integer)?.value?.takeIf { it >= 0 }
            ?: return XrefReading.NOT_FOLLOWED
        val decoding = decoding(dictionary) ?: return XrefReading.NOT_FOLLOWED
        val rows = decoding(SourceInput(source, data, length)).use { decoded ->
            Rows(decoded, widths.map(Long::toInt), budget).apply { readInto(index, entries) }
        }
        return if (rows.decodesTooMuch) XrefReading.DECODES_TOO_MUCH else XrefReading.READ
    }

    /**
     * Les données décodées du flux de dictionnaire [dictionary], qui commencent en [data] dans [source], au plus ce qui
     * reste à [budget] : un flux d'objets se décode comme un flux de références (D-062, B.5, point 3). Elles se tiennent
     * dans le tas : au-delà de [heapBytes], elles se décodent trop.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun decoded(
        source: ByteSource,
        dictionary: Map<String, PdfValue>,
        data: Long,
        budget: DecodingBudget,
        heapBytes: Int,
    ): DecodedData {
        val length = (dictionary[LENGTH] as? PdfValue.Integer)?.value?.takeIf { it >= 0 }
            ?: return DecodedData.NotFollowed
        val decoding = decoding(dictionary) ?: return DecodedData.NotFollowed
        val bytes = ByteArrayOutputStream()
        val block = ByteArray(DECODED_BLOCK_BYTES)
        decoding(SourceInput(source, data, length)).use { decoded ->
            while (true) {
                val count = decoded.read(block)
                if (count < 0) break
                if (!budget.spend(count) || count > heapBytes - bytes.size()) return DecodedData.DecodesTooMuch
                bytes.write(block, 0, count)
            }
        }
        return DecodedData.Decoded(bytes.toByteArray())
    }

    /**
     * Ce qui décode les données du flux, ou nul s'il ne le suit pas. La chaîne de filtres est celle de `/Filter` seul
     * (`COSStream.getFilters`) ; le Flate se lit par blocs, pas une ligne par appel à l'`Inflater` (F3).
     */
    private fun decoding(dictionary: Map<String, PdfValue>): ((InputStream) -> InputStream)? {
        val flate = when (val filter = dictionary[FILTER]) {
            null -> false
            is PdfValue.Name -> filter.name == FLATE || return null
            is PdfValue.Array -> when (filter.items.size) {
                0 -> false
                1 -> filter.items.single() == PdfValue.Name(FLATE) || return null
                else -> return null
            }
            else -> return null
        }
        if (!flate) return { it }
        val predictor = Predictor.of(parameters(dictionary) ?: return null) ?: return null
        return { raw -> predictor.wrap(FlateInput(raw).buffered(DECODED_BLOCK_BYTES)) }
    }

    /**
     * Les paramètres du seul filtre, comme `Filter.getDecodeParams` les prend (bytecode relu par `javap`) : la forme des
     * filtres dans `/F`, sinon `/Filter` ; les paramètres dans `/DP`, sinon `/DecodeParms`. Un nom et un dictionnaire :
     * ce dictionnaire ; deux tableaux : leur premier élément, s'il est un dictionnaire ; toute autre forme, et aucun
     * paramètre : vide. Nul là où PdfBox lirait une valeur que la passe ne distingue pas ([PdfValue.Other] : une
     * référence qu'il suivrait, un `null` qu'il sauterait).
     */
    private fun parameters(dictionary: Map<String, PdfValue>): Map<String, PdfValue>? {
        val parameters = dictionary[DP] ?: dictionary[DECODE_PARMS] ?: return emptyMap()
        val shape = dictionary[F] ?: dictionary[FILTER]
        if (parameters == PdfValue.Other || shape == PdfValue.Other) return null
        return when {
            shape is PdfValue.Name && parameters is PdfValue.Dictionary -> parameters.entries
            shape is PdfValue.Array && parameters is PdfValue.Array -> when (val first = parameters.items.firstOrNull()) {
                is PdfValue.Dictionary -> first.entries
                PdfValue.Other -> null
                else -> emptyMap()
            }
            else -> emptyMap()
        }
    }

    /** Les entiers directs de [value], un tableau ; nul si c'en est pas un, ou s'il porte autre chose. */
    private fun integers(value: PdfValue?): List<Long>? =
        (value as? PdfValue.Array)?.items?.map { (it as? PdfValue.Integer)?.value ?: return null }

    private const val W = "W"
    private const val INDEX = "Index"
    private const val SIZE = "Size"
    private const val LENGTH = "Length"
    private const val FILTER = "Filter"
    private const val F = "F"
    private const val FLATE = "FlateDecode"
    private const val DECODE_PARMS = "DecodeParms"
    private const val DP = "DP"
    private const val FIELDS = 3

    /** Ce que l'`Inflater` décode à chaque appel, au plus. */
    private const val DECODED_BLOCK_BYTES = 64 * 1024

    /** Un champ d'entrée tient dans un `Long` : au-delà, aucun producteur, et PdfBox déborderait. */
    private const val MAX_WIDTH = 8L
}

/** Ce qu'a donné le décodage d'un flux ([XrefStreamEntries.decoded]). */
internal sealed interface DecodedData {
    /** Ses données, décodées. */
    class Decoded(val bytes: ByteArray) : DecodedData

    /** La passe ne le suit pas : un filtre ou des paramètres qu'elle ne décode pas, une longueur qui n'est pas directe. */
    data object NotFollowed : DecodedData

    /** Il se décode au-delà de ce qui restait à la borne : le décodage s'est arrêté là. */
    data object DecodesTooMuch : DecodedData
}

/** Ce qu'a donné la lecture d'un flux de références ([XrefStreamEntries.read]). */
internal enum class XrefReading {
    /** Ses entrées sont lues. */
    READ,

    /** La passe ne le suit pas : un filtre ou des paramètres qu'elle ne décode pas. */
    NOT_FOLLOWED,

    /** Il se décode au-delà de ce qui restait à la borne : la lecture s'est arrêtée là. */
    DECODES_TOO_MUCH,
}

/**
 * Les octets que la passe peut encore décoder des flux de références d'une chaîne : une borne pour toute la chaîne,
 * décomptée flux après flux, et non pour chacun, une chaîne ayant jusqu'à 10 000 sections (D-060, F3).
 */
internal class DecodingBudget(private var remaining: Long) {
    /** Décompte [bytes] décodés ; faux s'ils franchissent la borne. */
    fun spend(bytes: Int): Boolean {
        remaining -= bytes
        return remaining >= 0
    }
}

/** Les lignes décodées d'un flux de références, de largeurs [widths] (`/W`), lues tant que [budget] en permet. */
private class Rows(private val data: InputStream, private val widths: List<Int>, private val budget: DecodingBudget) {
    private val row = ByteArray(widths.sum())

    /** Une ligne a franchi la borne de [budget] : la lecture s'est arrêtée avant de la donner. */
    var decodesTooMuch = false
        private set

    /** Donne à [entries] une entrée par numéro de [index], tant que les données en ont et qu'il en veut. */
    fun readInto(index: List<Long>, entries: XrefEntries) {
        // `PDFXrefStreamParser` lit tant que ses données n'en sont pas à la fin : des entrées de largeur nulle se lisent
        // toutes, sauf si les données sont vides.
        if (row.isEmpty() && data.read() < 0) return
        for (pair in index.indices step 2) {
            val first = index[pair]
            for (each in 0 until index[pair + 1]) {
                if (!entries.wantsMore || !next()) return
                val number = first + each
                val type = if (widths[0] == 0) 1 else field(0)
                when (type) {
                    0L -> entries.free(number)
                    1L -> entries.filed(number, offset = field(1))
                    else -> entries.stored(number, stream = field(1))
                }
            }
        }
    }

    /** La ligne suivante, entière, dans la borne ; faux si les données finissent avant, ou si elle la dépasse. */
    private fun next(): Boolean {
        var read = 0
        while (read < row.size) {
            val count = data.read(row, read, row.size - read)
            if (count < 0) return false
            read += count
        }
        decodesTooMuch = !budget.spend(row.size)
        return !decodesTooMuch
    }

    /** Le champ [field] de la ligne, un entier gros-boutiste, comme `PDFXrefStreamParser.parseValue`. */
    private fun field(field: Int): Long {
        val start = (0 until field).sumOf { widths[it] }
        var value = 0L
        for (at in start until start + widths[field]) value = value shl Byte.SIZE_BITS or (row[at].toLong() and BYTE_MASK)
        return value
    }

    private companion object {
        const val BYTE_MASK = 0xFFL
    }
}

/**
 * Le prédicteur d'un flux Flate (ISO 32000-1 §7.4.4.4), comme `Predictor` de PdfBox l'applique : aucun, TIFF 2 à
 * 8 bits par composante, ou PNG (10 à 15), dont chaque ligne dit son filtre.
 */
private class Predictor private constructor(
    private val png: Boolean,
    private val bytesPerPixel: Int,
    private val rowBytes: Int,
) {
    fun wrap(input: InputStream): InputStream = if (rowBytes == 0) input else PredictedInput(input, this)

    /** Décode [row], d'après la ligne d'avant [previous] (des zéros pour la première), et le filtre [tag] de PNG. */
    fun decode(tag: Int, row: ByteArray, previous: ByteArray) {
        for (at in row.indices) {
            val left = if (at >= bytesPerPixel) row[at - bytesPerPixel].toInt() and BYTE else 0
            val above = previous[at].toInt() and BYTE
            val aboveLeft = if (at >= bytesPerPixel) previous[at - bytesPerPixel].toInt() and BYTE else 0
            val predicted = when {
                !png -> left
                tag == SUB -> left
                tag == UP -> above
                tag == AVERAGE -> (left + above) / 2
                tag == PAETH -> paeth(left, above, aboveLeft)
                else -> 0 // NONE, et un filtre inconnu, que PdfBox laisse tel quel
            }
            row[at] = (row[at] + predicted).toByte()
        }
    }

    /** Les octets d'une ligne codée : celle de PNG commence par son filtre. */
    val encodedRowBytes: Int get() = if (png) rowBytes + 1 else rowBytes

    val decodedRowBytes: Int get() = rowBytes

    companion object {
        /** Le prédicteur de [parameters] ; nul s'il ne le suit pas. */
        // ReturnCount : chaque paramètre qui ne va pas arrête la lecture, comme dans `XrefStreamEntries`.
        @Suppress("ReturnCount")
        fun of(parameters: Map<String, PdfValue>): Predictor? {
            val predictor = integer(parameters, PREDICTOR_KEY, default = 1) ?: return null
            val colors = integer(parameters, COLORS_KEY, default = 1)?.takeIf { it in 1..MAX_COLORS } ?: return null
            val bits = integer(parameters, BITS_KEY, default = BITS_PER_BYTE)?.takeIf { it in BITS_ALLOWED } ?: return null
            val columns = integer(parameters, COLUMNS_KEY, default = 1)?.takeIf { it in 1..MAX_COLUMNS } ?: return null
            val pixelBits = colors * bits
            val rowBytes = ((columns * pixelBits + BITS_PER_BYTE - 1) / BITS_PER_BYTE).toInt()
            val bytesPerPixel = ((pixelBits + BITS_PER_BYTE - 1) / BITS_PER_BYTE).toInt()
            return when {
                predictor == 1L -> Predictor(png = false, bytesPerPixel, rowBytes = 0)
                predictor == TIFF && bits == BITS_PER_BYTE -> Predictor(png = false, bytesPerPixel, rowBytes)
                predictor in PNG -> Predictor(png = true, bytesPerPixel, rowBytes)
                else -> null
            }
        }

        private fun integer(parameters: Map<String, PdfValue>, key: String, default: Long): Long? =
            when (val value = parameters[key]) {
                null -> default
                is PdfValue.Integer -> value.value
                else -> null
            }

        private fun paeth(left: Int, above: Int, aboveLeft: Int): Int {
            val estimate = left + above - aboveLeft
            val toLeft = kotlin.math.abs(estimate - left)
            val toAbove = kotlin.math.abs(estimate - above)
            val toAboveLeft = kotlin.math.abs(estimate - aboveLeft)
            return when {
                toLeft <= toAbove && toLeft <= toAboveLeft -> left
                toAbove <= toAboveLeft -> above
                else -> aboveLeft
            }
        }

        private const val PREDICTOR_KEY = "Predictor"
        private const val COLORS_KEY = "Colors"
        private const val BITS_KEY = "BitsPerComponent"
        private const val COLUMNS_KEY = "Columns"
        private const val TIFF = 2L
        private val PNG = 10L..15L
        private const val BITS_PER_BYTE = 8L
        private val BITS_ALLOWED = setOf(1L, 2L, 4L, 8L, 16L)
        private const val MAX_COLORS = 32L

        /** Une ligne de quelques Kio au plus : celle d'une table en fait une vingtaine d'octets. */
        private const val MAX_COLUMNS = 4096L

        private const val BYTE = 0xFF
        private const val SUB = 1
        private const val UP = 2
        private const val AVERAGE = 3
        private const val PAETH = 4
    }
}

/** Les lignes décodées par [predictor] des données de [input], une ligne codée entière à la fois. */
private class PredictedInput(private val input: InputStream, private val predictor: Predictor) : InputStream() {
    private val encoded = ByteArray(predictor.encodedRowBytes)
    private var previous = ByteArray(predictor.decodedRowBytes)
    private var current = ByteArray(predictor.decodedRowBytes)
    private var served = current.size

    override fun read(): Int {
        if (served == current.size && !nextRow()) return -1
        return current[served++].toInt() and BYTE
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = when {
        length == 0 -> 0
        served == current.size && !nextRow() -> -1
        else -> minOf(length, current.size - served).also { count ->
            current.copyInto(bytes, offset, served, served + count)
            served += count
        }
    }

    override fun close() = input.close()

    /** Décode la ligne suivante ; faux si les données finissent avant qu'elle soit entière. */
    private fun nextRow(): Boolean {
        var read = 0
        while (read < encoded.size) {
            val count = input.read(encoded, read, encoded.size - read)
            if (count < 0) return false
            read += count
        }
        val tagged = encoded.size > current.size
        previous = current.also { current = previous }
        encoded.copyInto(current, 0, if (tagged) 1 else 0)
        predictor.decode(if (tagged) encoded[0].toInt() else 0, current, previous)
        served = 0
        return true
    }

    private companion object {
        const val BYTE = 0xFF
    }
}

/**
 * Le décodage Flate de [input] comme `FlateFilter` de PdfBox le fait (bytecode de PdfBox-Android 2.0.27) : les deux
 * octets de l'en-tête zlib sautés sans être lus, puis le Deflate brut, sans la somme de contrôle de la fin. Un en-tête
 * faux, que zlib refuserait, ne cache donc rien des entrées que PdfBox lit (D-061, E4). Il finit sans erreur là où les
 * données cessent de se décoder, corrompues ou tronquées, comme PdfBox garde ce qu'il a décodé. Une lecture de [input]
 * qui échoue lève, elle.
 */
private class FlateInput(private val input: InputStream) : InputStream() {
    private val inflater = Inflater(true)
    private val compressed = ByteArray(CHUNK_BYTES)
    private var ended = false
    private var headerSkipped = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var count = 0
        while (count == 0 && !ended) {
            count = inflate(bytes, offset, length)
            if (count == 0) refill()
        }
        return if (count > 0) count else -1
    }

    /** Donne à l'inflateur les octets compressés suivants, s'il en attend ; sinon, ou à la fin de [input], c'est fini. */
    private fun refill() {
        if (!headerSkipped) {
            repeat(ZLIB_HEADER_BYTES) { input.read() }
            headerSkipped = true
        }
        when {
            inflater.finished() || inflater.needsDictionary() -> ended = true
            inflater.needsInput() -> {
                val read = input.read(compressed)
                if (read < 0) ended = true else inflater.setInput(compressed, 0, read)
            }
        }
    }

    override fun close() {
        inflater.end()
        input.close()
    }

    private fun inflate(bytes: ByteArray, offset: Int, length: Int): Int = try {
        inflater.inflate(bytes, offset, length)
    } catch (expected: DataFormatException) {
        ended = true
        0
    }

    private companion object {
        const val BYTE = 0xFF
        const val CHUNK_BYTES = 64 * 1024
        const val ZLIB_HEADER_BYTES = 2
    }
}

/** Les [length] octets de [source] à partir de [start], bornés à sa fin, lus par morceaux. */
private class SourceInput(private val source: ByteSource, start: Long, length: Long) : InputStream() {
    private var position = start
    private val end = if (length > source.length - start) source.length else start + length

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = when {
        length == 0 -> 0
        position >= end -> -1
        else -> minOf(length.toLong(), end - position, CHUNK_BYTES).toInt().also { count ->
            source.read(position, count).copyInto(bytes, offset)
            position += count
        }
    }

    private companion object {
        const val BYTE = 0xFF
        const val CHUNK_BYTES = 64L * 1024
    }
}
