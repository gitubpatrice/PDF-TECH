package com.pdftech.pdf_tech.engine.document

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * La chaîne des références croisées d'un PDF, lue dans ses octets : le dernier `startxref` désigne une section
 * (table `xref` suivie de son `trailer`, ou flux `/Type /XRef`), et chaque `/Prev` ou `/XRefStm` d'une section aussi,
 * sans boucle. C'est ce qu'exige un ajout incrémental : sa section pointe vers la dernière par `/Prev`, et un lecteur
 * remonte la chaîne. PdfBox, lui, répare sans le dire (il retrouve les objets en balayant le fichier) : on ne lit pas
 * son drapeau interne (docs/phase1/P6-enregistrement.md, « Structure à réparer »). Repris du prototype
 * (`save/StructureCheck.kt`).
 *
 * Tolérances, celles des lecteurs courants : des blancs avant la section désignée ; `startxref` cherché dans les
 * [TAIL_BYTES] derniers octets, quelques déchets après `%%EOF` compris.
 */
// ReturnCount : une lecture de syntaxe s'arrête au premier octet qui ne va pas, par un retour ; c'est le code du
// prototype, jugé par le banc de P6, gardé tel quel plutôt que tordu pour un compte de retours.
@Suppress("ReturnCount")
internal object StructureCheck {
    /** @throws java.io.IOException les octets de [source] ne se lisent pas. */
    fun isSound(source: ByteSource): Boolean {
        val pending = ArrayDeque(listOf(lastStartXref(source) ?: return false))
        val visited = HashSet<Long>()
        while (pending.isNotEmpty()) {
            val offset = pending.removeFirst()
            if (!visited.add(offset) || visited.size > MAX_SECTIONS) return false
            pending += linksOfSectionAt(source, offset) ?: return false
        }
        return true
    }

    /** La position que donne le dernier `startxref` de la fin du fichier. */
    private fun lastStartXref(source: ByteSource): Long? {
        val tailStart = maxOf(0L, source.length - TAIL_BYTES)
        val tail = source.read(tailStart, (source.length - tailStart).toInt())
        val keyword = lastIndexOf(tail, STARTXREF)
        if (keyword < 0) return null
        return PdfScanner(source, tailStart + keyword + STARTXREF.size).run {
            skipBlanks()
            integer()
        }
    }

    /** Les sections que désigne celle qui commence en [offset] ; nul si [offset] ne désigne pas une section. */
    private fun linksOfSectionAt(source: ByteSource, offset: Long): List<Long>? {
        if (offset < 0) return null // un /Prev négatif ; au-delà de la fin, la lecture ne trouve rien
        val scanner = PdfScanner(source, offset)
        scanner.skipBlanks(comments = false)
        val dictionary = if (scanner.consume("xref")) {
            if (!scanner.skipTableEntries() || !scanner.consume("trailer")) return null
            scanner.skipBlanks()
            scanner.dictionary() ?: return null
        } else {
            if (!scanner.objectHeader()) return null
            scanner.skipBlanks()
            scanner.dictionary()?.takeIf { it[TYPE] == PdfValue.Name(XREF) } ?: return null
        }
        return listOf(PREV, XREF_STREAM).mapNotNull { key ->
            when (val link = dictionary[key]) {
                null -> null
                is PdfValue.Integer -> link.value
                else -> return null // une position doit être un entier direct
            }
        }
    }

    /**
     * Le nom `/Encrypt` paraît dans les octets de [source] : entier, suivi d'un blanc, d'un délimiteur ou de la fin.
     * Une lecture des octets, pas de la syntaxe : le nom compte aussi dans une chaîne ou un flux non compressé, et une
     * écriture en `#xx` lui échappe (aucun producteur n'en écrit pour ce nom). C'est le doute de [DocumentFacts] sur
     * un fichier que PdfBox a réparé, où un refus de trop vaut mieux qu'un document chiffré lu en clair.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun namesEncryption(source: ByteSource): Boolean {
        var start = 0L
        while (start < source.length) {
            val window = source.read(start, minOf(WINDOW_BYTES, source.length - start).toInt())
            val atEnd = start + window.size == source.length
            if (containsEncrypt(window, atEnd)) return true
            if (atEnd) return false
            // La fenêtre suivante reprend le nom qu'a coupé celle-ci, et l'octet qui le suit.
            start += window.size - ENCRYPT.size
        }
        return false
    }

    private fun containsEncrypt(window: ByteArray, atEnd: Boolean): Boolean =
        (0..window.size - ENCRYPT.size).any { start ->
            ENCRYPT.indices.all { window[start + it] == ENCRYPT[it] } && endsName(window, start + ENCRYPT.size, atEnd)
        }

    /** L'octet en [at] termine un nom ; la fin de [window] le termine si c'est celle du fichier. */
    private fun endsName(window: ByteArray, at: Int, atEnd: Boolean): Boolean =
        if (at == window.size) atEnd else PdfScanner.endsName(window[at].toInt() and BYTE_MASK)

    private fun lastIndexOf(haystack: ByteArray, needle: ByteArray): Int =
        (haystack.size - needle.size downTo 0).firstOrNull { start ->
            needle.indices.all { haystack[start + it] == needle[it] }
        } ?: -1

    /** Assez pour `startxref`, sa position et `%%EOF`, et les déchets que tolèrent les lecteurs après la fin. */
    private const val TAIL_BYTES = 2048L

    /** Une chaîne plus longue est une boucle ou un fichier fabriqué pour en faire une. */
    private const val MAX_SECTIONS = 10_000

    private val STARTXREF = "startxref".toByteArray(Charsets.US_ASCII)
    private val ENCRYPT = "/Encrypt".toByteArray(Charsets.US_ASCII)
    private const val TYPE = "Type"
    private const val XREF = "XRef"
    private const val PREV = "Prev"
    private const val XREF_STREAM = "XRefStm"
}

/** Ce que [PdfScanner] lit d'une valeur de dictionnaire : un nom, un entier direct, ou autre chose (sautée). */
internal sealed interface PdfValue {
    data class Name(val name: String) : PdfValue
    data class Integer(val value: Long) : PdfValue
    data object Other : PdfValue
}

/** Des octets lus par morceaux : le fichier ouvert, ou un tableau pour les essais. */
internal interface ByteSource {
    val length: Long

    /** Les [size] octets à partir de [offset], tous. */
    fun read(offset: Long, size: Int): ByteArray
}

/**
 * Les octets du fichier ouvert, en lectures positionnelles comme [ChannelRandomAccess] : la position du descripteur
 * n'est pas touchée, et chaque lecture passe par [reads]. [checkpoint] avant chaque lecture : un long contrôle s'annule
 * (§3).
 */
internal class ChannelBytes(
    private val channel: FileChannel,
    private val reads: ChannelReads,
    private val checkpoint: () -> Unit,
) : ByteSource {
    override val length: Long = reads.of { channel.size() }

    /**
     * @throws EOFException le fichier a raccourci depuis son ouverture : ses octets, pas le descripteur.
     * @throws InputReadException le descripteur ne s'est pas lu.
     */
    override fun read(offset: Long, size: Int): ByteArray {
        checkpoint()
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) {
            if (reads.of { channel.read(buffer, offset + buffer.position()) } < 0) {
                throw EOFException("$size octets demandés en $offset, ${buffer.remaining()} manquent")
            }
        }
        return buffer.array()
    }
}

/**
 * Une lecture séquentielle de la syntaxe PDF (ISO 32000-1 §7.2 et §7.3), juste ce qu'il faut pour une section de
 * références croisées : blancs et commentaires, mots-clés, en-tête d'objet, et un dictionnaire dont on garde les
 * noms et les entiers directs du premier niveau. Tout le reste est sauté selon sa syntaxe, sans être interprété.
 */
// Une fonction par production de la syntaxe, qui s'arrête au premier octet qui ne va pas, et des conditions qui sont
// des classes de caractères de la norme : même raison que pour StructureCheck.
@Suppress("TooManyFunctions", "ReturnCount", "ComplexCondition")
internal class PdfScanner(private val source: ByteSource, private var position: Long) {

    private var window = ByteArray(0)
    private var windowStart = 0L

    private fun peek(ahead: Int = 0): Int {
        val at = position + ahead
        if (at >= source.length) return END
        if (at < windowStart || at >= windowStart + window.size) {
            windowStart = at
            window = source.read(at, minOf(WINDOW_BYTES, source.length - at).toInt())
        }
        return window[(at - windowStart).toInt()].toInt() and BYTE_MASK
    }

    private fun advance(count: Int = 1) {
        position += count
    }

    fun consume(keyword: String): Boolean {
        if (keyword.indices.any { peek(it) != keyword[it].code }) return false
        advance(keyword.length)
        return true
    }

    fun skipBlanks(comments: Boolean = true) {
        while (true) {
            when {
                peek() in WHITESPACE -> advance()
                comments && peek() == '%'.code -> while (peek() != END && peek() != LF && peek() != CR) advance()
                else -> return
            }
        }
    }

    /** Un entier non signé ; nul s'il n'y en a pas là. */
    fun integer(): Long? {
        var value = 0L
        var digits = 0
        while (peek() in DIGITS) {
            if (++digits > MAX_DIGITS) return null
            value = value * DECIMAL + (peek() - '0'.code)
            advance()
        }
        return value.takeIf { digits > 0 }
    }

    /** `N G obj` ; vrai s'il est là, et lu. */
    fun objectHeader(): Boolean {
        integer() ?: return false
        if (peek() !in WHITESPACE) return false
        skipBlanks()
        integer() ?: return false
        skipBlanks()
        return consume("obj")
    }

    /** Les lignes d'une table `xref` (en-têtes de sous-section et entrées) : chiffres, blancs, `f` et `n` seulement. */
    fun skipTableEntries(): Boolean {
        while (peek() in DIGITS || peek() in WHITESPACE || peek() == 'f'.code || peek() == 'n'.code) advance()
        return peek() != END
    }

    /** Un dictionnaire ; ses entrées du premier niveau qui sont un nom ou un entier direct. Nul s'il est mal formé. */
    fun dictionary(depth: Int = 0): Map<String, PdfValue>? {
        if (depth > MAX_DEPTH || !consume("<<")) return null
        val entries = HashMap<String, PdfValue>()
        while (true) {
            skipBlanks()
            if (consume(">>")) return entries
            val key = name() ?: return null
            skipBlanks()
            entries[key] = value(depth) ?: return null
        }
    }

    private fun value(depth: Int): PdfValue? = when (val first = peek()) {
        '/'.code -> name()?.let(PdfValue::Name)
        '('.code -> if (skipLiteralString()) PdfValue.Other else null
        '<'.code -> if (peek(1) == '<'.code) dictionary(depth + 1)?.let { PdfValue.Other } else skipHexString()
        '['.code -> skipArray(depth + 1)
        in DIGITS, '+'.code, '-'.code, '.'.code -> number()
        END -> null
        else -> if (first.toChar().isLetter()) keyword() else null
    }

    /** Un nom, sans la barre ; les `#xx` sont gardés tels quels (les noms lus ici n'en ont pas). */
    private fun name(): String? {
        if (!consume("/")) return null
        val text = StringBuilder()
        while (peek() != END && peek() !in WHITESPACE && peek() !in DELIMITERS) {
            text.append(peek().toChar())
            advance()
        }
        return text.toString().takeIf { it.isNotEmpty() }
    }

    /** Un nombre, ou une référence `N G R` (alors [PdfValue.Other] : une position n'est jamais indirecte). */
    private fun number(): PdfValue? {
        val text = StringBuilder()
        while (peek() in DIGITS || peek() == '+'.code || peek() == '-'.code || peek() == '.'.code) {
            text.append(peek().toChar())
            advance()
        }
        val token = text.toString()
        val integer = token.toLongOrNull() ?: return PdfValue.Other.takeIf { token.toDoubleOrNull() != null }
        val afterNumber = position
        skipBlanks()
        if (integer >= 0 && integer() != null) {
            skipBlanks()
            if (consume("R")) return PdfValue.Other
        }
        position = afterNumber
        return PdfValue.Integer(integer)
    }

    private fun keyword(): PdfValue {
        while (peek() != END && peek().toChar().isLetter()) advance()
        return PdfValue.Other
    }

    private fun skipArray(depth: Int): PdfValue? {
        if (depth > MAX_DEPTH) return null
        advance()
        while (true) {
            skipBlanks()
            if (consume("]")) return PdfValue.Other
            value(depth) ?: return null
        }
    }

    private fun skipLiteralString(): Boolean {
        advance()
        var open = 1
        while (open > 0) {
            when (peek()) {
                END -> return false
                '\\'.code -> advance()
                '('.code -> open++
                ')'.code -> open--
            }
            advance()
        }
        return true
    }

    private fun skipHexString(): PdfValue? {
        advance()
        while (peek() != '>'.code) {
            if (peek() == END) return null
            advance()
        }
        advance()
        return PdfValue.Other
    }

    internal companion object {
        private const val END = -1
        private const val LF = 0x0A
        private const val CR = 0x0D
        private const val DECIMAL = 10
        private const val MAX_DIGITS = 18
        private const val MAX_DEPTH = 64
        private val DIGITS = '0'.code..'9'.code

        /** ISO 32000-1 tableau 1. */
        private val WHITESPACE = setOf(0x00, 0x09, 0x0A, 0x0C, 0x0D, 0x20)

        /** ISO 32000-1 tableau 2. */
        private val DELIMITERS = "()<>[]{}/%".map { it.code }.toSet()

        /** [byte] termine un nom (ISO 32000-1 §7.3.5) : un blanc ou un délimiteur. */
        fun endsName(byte: Int): Boolean = byte in WHITESPACE || byte in DELIMITERS
    }
}

/** Ce que lisent d'un coup [PdfScanner] et [StructureCheck.namesEncryption]. */
private const val WINDOW_BYTES = 64L * 1024

private const val BYTE_MASK = 0xFF
