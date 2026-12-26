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
 * [TAIL_BYTES] derniers octets, quelques déchets après `%%EOF` compris ; un `/Prev` ou un `/XRefStm` de 0 ou moins,
 * qui n'est pas un lien (PdfBox arrête là la chaîne, ou saute le flux : `COSParser.parseXref`).
 */
// ReturnCount : une lecture de syntaxe s'arrête au premier octet qui ne va pas, par un retour ; c'est le code du
// prototype, jugé par le banc de P6, gardé tel quel plutôt que tordu pour un compte de retours.
@Suppress("ReturnCount")
internal object StructureCheck {
    /**
     * La chaîne de [source], section par section, dans l'ordre où un lecteur les fait passer : la dernière, puis le flux
     * que désigne son `/XRefStm` (fichier hybride), puis la section de son `/Prev`, et ainsi de suite. Elle s'arrête à la
     * première section introuvable ou qui boucle, et garde celles d'avant.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun chain(source: ByteSource): XrefChain {
        val sections = ArrayList<XrefSection>()
        val pending = ArrayDeque(listOf(lastStartXref(source) ?: return XrefChain(sections, sound = false)))
        val visited = HashSet<Long>()
        while (pending.isNotEmpty()) {
            val offset = pending.removeFirst()
            val fresh = visited.add(offset) && visited.size <= MAX_SECTIONS
            val section = if (fresh) sectionAt(source, offset) else null
            val links = section?.links() ?: return XrefChain(sections, sound = false)
            sections += section
            pending += links
        }
        return XrefChain(sections, sound = true)
    }

    /**
     * La position que donne le dernier `startxref` de la fin du fichier ; nul s'il n'y en a pas, ou s'il suit le
     * dernier `%%EOF`. PdfBox prend le dernier `startxref` d'avant le dernier `%%EOF` (`getStartxrefOffset`), PDFium
     * le dernier tout court : un ajout final sans son `%%EOF` ne se lit pas pareil des deux côtés, et la chaîne est à
     * réparer.
     */
    private fun lastStartXref(source: ByteSource): Long? {
        val tailStart = maxOf(0L, source.length - TAIL_BYTES)
        val tail = source.read(tailStart, (source.length - tailStart).toInt())
        val keyword = lastIndexOf(tail, STARTXREF)
        val end = lastIndexOf(tail, EOF_MARKER).takeIf { it >= 0 } ?: tail.size
        if (keyword < 0 || keyword > end) return null
        return PdfScanner(source, tailStart + keyword + STARTXREF.size).run {
            skipBlanks()
            integer()
        }
    }

    /** La section qui commence en [offset] ; nul si [offset] n'en désigne pas une. */
    private fun sectionAt(source: ByteSource, offset: Long): XrefSection? {
        val scanner = PdfScanner(source, offset)
        scanner.skipBlanks(comments = false)
        return if (scanner.consume("xref")) {
            val entries = scanner.position
            if (!scanner.skipTableEntries() || !scanner.consume("trailer")) return null
            scanner.skipBlanks()
            XrefSection(scanner.dictionary() ?: return null, entries, isStream = false)
        } else {
            if (!scanner.objectHeader()) return null
            scanner.skipBlanks()
            val dictionary = scanner.dictionary()?.takeIf { it[TYPE] == PdfValue.Name(XREF) } ?: return null
            XrefSection(dictionary, scanner.streamData(), isStream = true)
        }
    }

    /**
     * Les sections que désigne celle-ci, `/XRefStm` d'abord, sans les liens de 0 ou moins ; nul si l'un n'est pas un
     * entier direct.
     */
    private fun XrefSection.links(): List<Long>? = listOf(XREF_STREAM, PREV).mapNotNull { key ->
        when (val link = dictionary[key]) {
            null -> null
            is PdfValue.Integer -> link.value.takeIf { it > 0 }
            else -> return null // une position doit être un entier direct
        }
    }

    /**
     * Le document de [source], de chaîne [chain], nomme un chiffrement (D-061, E4) : une règle pour l'admission et pour
     * [DocumentFacts], qui refuse un document chiffré que PdfBox lirait en clair. Si [chain] tient, une de ses sections
     * le nomme ([XrefChain.namesEncryption]), exact. Sinon, le nom paraît dans les octets ([namedAnywhere]).
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun namesEncryption(source: ByteSource, chain: XrefChain): Boolean = chain.namesEncryption ?: namedAnywhere(source)

    /**
     * Le nom `/Encrypt` paraît dans les octets de [source] : entier, suivi d'un blanc, d'un délimiteur ou de la fin.
     * Une lecture des octets, pas de la syntaxe : le nom compte aussi dans une chaîne ou un flux non compressé, et une
     * écriture en `#xx` lui échappe (aucun producteur n'en écrit pour ce nom). C'est le doute sur un fichier que PdfBox
     * a réparé, où un refus de trop vaut mieux qu'un document chiffré lu en clair.
     */
    private fun namedAnywhere(source: ByteSource): Boolean {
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
    private val EOF_MARKER = "%%EOF".toByteArray(Charsets.US_ASCII)
    private val ENCRYPT = "/Encrypt".toByteArray(Charsets.US_ASCII)
    private const val TYPE = "Type"
    private const val XREF = "XRef"
    private const val PREV = "Prev"
    private const val XREF_STREAM = "XRefStm"
}

/** Les sections d'une chaîne de références croisées ([StructureCheck.chain]) ; [sound] : elle tient jusqu'au bout. */
internal class XrefChain(val sections: List<XrefSection>, val sound: Boolean) {
    /**
     * Une section nomme `/Encrypt` : PdfBox réunit les trailers de toute la chaîne dans celui qu'il lit
     * (`XrefTrailerResolver`). Nul si la chaîne ne tient pas : ses sections ne disent pas tout.
     */
    val namesEncryption: Boolean? get() = sections.any { ENCRYPT in it.dictionary }.takeIf { sound }

    private companion object {
        const val ENCRYPT = "Encrypt"
    }
}

/**
 * Une section de références croisées : une table `xref` ou un flux `/Type /XRef` ([isStream]), son dictionnaire (le
 * trailer de la table, celui du flux), et la position de ses entrées : la première ligne de la table, ou les données
 * du flux ; nul si le flux n'a pas son mot-clé `stream`.
 */
internal class XrefSection(val dictionary: Map<String, PdfValue>, val entries: Long?, val isStream: Boolean)

/**
 * Ce que [PdfScanner] lit d'une valeur de dictionnaire : un nom, un entier direct, un tableau ou un dictionnaire de
 * ces valeurs, ou autre chose (sautée : chaîne, réel, référence, mot-clé).
 */
internal sealed interface PdfValue {
    data class Name(val name: String) : PdfValue
    data class Integer(val value: Long) : PdfValue
    data class Array(val items: List<PdfValue>) : PdfValue
    data class Dictionary(val entries: Map<String, PdfValue>) : PdfValue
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
 * références croisées : blancs et commentaires, mots-clés, en-tête d'objet, lignes d'une table, début des données d'un
 * flux, et un dictionnaire dont on garde les noms, les entiers directs, et les tableaux et dictionnaires qui en sont
 * faits. Tout le reste est sauté selon sa syntaxe, sans être interprété.
 */
// Une fonction par production de la syntaxe, qui s'arrête au premier octet qui ne va pas, et des conditions qui sont
// des classes de caractères de la norme : même raison que pour StructureCheck.
@Suppress("TooManyFunctions", "ReturnCount", "ComplexCondition")
internal class PdfScanner(private val source: ByteSource, position: Long) {
    /** La position de l'octet que lira la prochaine lecture. */
    var position: Long = position
        private set

    private var window = ByteArray(0)
    private var windowStart = 0L

    /**
     * L'octet à [ahead] de la position, ou [END] hors du fichier : au-delà de sa fin, ou avant son début (une position
     * négative, qu'un champ de 8 octets d'un flux de références peut donner).
     */
    private fun peek(ahead: Int = 0): Int {
        val at = position + ahead
        if (at < 0 || at >= source.length) return END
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

    /**
     * Les lignes d'une table `xref`, depuis la première, données à [entries] comme `COSParser.parseXrefTable` les lit :
     * un en-tête de sous-section (`premier compte`) donne le numéro de l'entrée qui le suit, et chaque entrée
     * (`position génération n` ou `f`) celui de la suivante ; une entrée `n` est en usage, sauf à la position 0. Elles
     * s'arrêtent à ce qui n'est pas un chiffre (`trailer`), ou quand [entries] en a assez. Faux si une ligne ne se lit
     * pas.
     */
    fun tableEntries(entries: XrefEntries): Boolean {
        var number = 0L
        while (entries.wantsMore) {
            skipBlanks(comments = false)
            if (peek() !in DIGITS) return true
            val first = integer() ?: return false
            skipBlanks(comments = false)
            integer() ?: return false
            skipBlanks(comments = false)
            when (peek()) {
                // Une entrée `n` à la position 0, `COSParser` l'ignore : libre pour lui.
                'n'.code -> if (first > 0) entries.filed(number++, offset = first) else entries.free(number++)
                'f'.code -> entries.free(number++)
                else -> {
                    number = first
                    continue
                }
            }
            advance()
        }
        return true
    }

    /**
     * Après le dictionnaire d'un flux, son mot-clé `stream` et sa fin de ligne (CR LF, LF ou CR, comme PdfBox) : la
     * position de ses données ; nul si le mot-clé manque.
     */
    fun streamData(): Long? {
        skipBlanks()
        if (!consume("stream")) return null
        if (peek() == CR) advance()
        if (peek() == LF) advance()
        return position
    }

    /**
     * Un dictionnaire ; ses entrées qui sont un nom, un entier direct, ou un tableau ou un dictionnaire de ces valeurs.
     * Nul s'il est mal formé.
     */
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

    /**
     * Un dictionnaire dont chaque valeur est gardée en jetons (D-062, B.5, point 3) : de quoi comparer deux définitions
     * d'un objet, blancs et commentaires mis à part, là où [dictionary] réduit une référence, une chaîne ou un réel à
     * [PdfValue.Other]. Un jeton : un nom (avec sa barre), un nombre, une référence (trois jetons, `N G R`), une chaîne
     * telle qu'écrite, un mot-clé, ou un délimiteur de tableau ou de dictionnaire. Nul s'il est mal formé.
     */
    fun dictionaryTokens(): Map<String, List<String>>? {
        if (!consume("<<")) return null
        val entries = HashMap<String, List<String>>()
        while (true) {
            skipBlanks()
            if (consume(">>")) return entries
            val key = name() ?: return null
            val tokens = ArrayList<String>()
            if (!valueTokens(tokens, depth = 0)) return null
            entries[key] = tokens
        }
    }

    /** Ajoute à [tokens] ceux de la valeur qui suit les blancs ; faux si elle est mal formée. */
    private fun valueTokens(tokens: MutableList<String>, depth: Int): Boolean {
        skipBlanks()
        if (depth > MAX_DEPTH) return false
        return when (val first = peek()) {
            '/'.code -> {
                val name = name() ?: return false
                tokens += "/$name"
                true
            }
            '('.code -> written(tokens) { skipLiteralString() }
            '<'.code -> if (peek(1) == '<'.code) nestedTokens(tokens, depth) else written(tokens) { skipHexString() != null }
            '['.code -> arrayTokens(tokens, depth)
            in DIGITS, '+'.code, '-'.code, '.'.code -> numberTokens(tokens)
            END -> false
            else -> first.toChar().isLetter() && written(tokens) {
                keyword()
                true
            }
        }
    }

    /** Un nombre, et `G R` s'il est le numéro d'une référence. */
    private fun numberTokens(tokens: MutableList<String>): Boolean {
        if (!written(tokens) { numeral() != null }) return false
        val afterNumber = position
        skipBlanks()
        val generation = integer()
        if (generation != null) {
            skipBlanks()
            if (consume("R")) {
                tokens += generation.toString()
                tokens += "R"
                return true
            }
        }
        position = afterNumber
        return true
    }

    private fun arrayTokens(tokens: MutableList<String>, depth: Int): Boolean {
        advance()
        tokens += "["
        while (true) {
            skipBlanks()
            if (consume("]")) {
                tokens += "]"
                return true
            }
            if (!valueTokens(tokens, depth + 1)) return false
        }
    }

    private fun nestedTokens(tokens: MutableList<String>, depth: Int): Boolean {
        advance(2)
        tokens += "<<"
        while (true) {
            skipBlanks()
            if (consume(">>")) {
                tokens += ">>"
                return true
            }
            tokens += "/" + (name() ?: return false)
            if (!valueTokens(tokens, depth + 1)) return false
        }
    }

    /** Ajoute à [tokens] les octets que [read] a lus, tels qu'écrits ; faux si [read] échoue. */
    private inline fun written(tokens: MutableList<String>, read: () -> Boolean): Boolean {
        val start = position
        if (!read()) return false
        tokens += String(source.read(start, (position - start).toInt()), Charsets.ISO_8859_1)
        return true
    }

    private fun value(depth: Int): PdfValue? = when (val first = peek()) {
        '/'.code -> name()?.let(PdfValue::Name)
        '('.code -> if (skipLiteralString()) PdfValue.Other else null
        '<'.code -> if (peek(1) == '<'.code) dictionary(depth + 1)?.let(PdfValue::Dictionary) else skipHexString()
        '['.code -> array(depth + 1)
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
        val token = numeral() ?: return null
        val integer = token.toLongOrNull() ?: return PdfValue.Other
        val afterNumber = position
        skipBlanks()
        if (integer >= 0 && integer() != null) {
            skipBlanks()
            if (consume("R")) return PdfValue.Other
        }
        position = afterNumber
        return PdfValue.Integer(integer)
    }

    /** Les caractères d'un nombre, tels qu'écrits ; nul s'ils n'en font pas un. */
    private fun numeral(): String? {
        val text = StringBuilder()
        while (peek() in DIGITS || peek() == '+'.code || peek() == '-'.code || peek() == '.'.code) {
            text.append(peek().toChar())
            advance()
        }
        return text.toString().takeIf { it.toDoubleOrNull() != null }
    }

    private fun keyword(): PdfValue {
        while (peek() != END && peek().toChar().isLetter()) advance()
        return PdfValue.Other
    }

    private fun array(depth: Int): PdfValue? {
        if (depth > MAX_DEPTH) return null
        advance()
        val items = ArrayList<PdfValue>()
        while (true) {
            skipBlanks()
            if (consume("]")) return PdfValue.Array(items)
            items += value(depth) ?: return null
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
