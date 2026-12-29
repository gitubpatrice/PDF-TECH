package com.pdftech.pdf_tech.data.files

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Les noms de fichiers (D-063, C3 et E1). Un nom reçu d'un fournisseur est une donnée hostile : il peut porter une barre,
 * un caractère qui renverse le sens d'écriture (« fdp.exe » lu « exe.pdf »), ou mille lettres.
 */
object FileNames {
    /** Assez court pour qu'un numéro, une date, ou l'habillage d'un fichier de travail tiennent dans les 255 octets d'un nom. */
    const val MAX_BYTES = 200

    /** Ce que MediaStore essaie avant de renoncer : le nom, puis « (1) » à « (31) ». La porte s'y tient partout. */
    private const val ATTEMPTS = 32

    private const val MAX_EXTENSION = 10
    private const val PDF_ENDING = ".pdf"
    private const val REPLACEMENT = '_'

    /** Refusés par les systèmes de fichiers d'une carte SD, donc par Android pour tout le stockage partagé. */
    private const val FORBIDDEN = "/\\:*?\"<>|"

    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss")

    /** Les invisibles qu'une écriture demande : liaison et non-liaison (persan, langues de l'Inde, émojis composés). */
    private const val JOINERS = "\u200C\u200D"

    /**
     * [name] sans danger : une barre devient « _ », l'invisible et les points de tête partent, le trop long est coupé. Nul
     * si rien ne reste.
     */
    fun safe(name: String): String? {
        val kept = StringBuilder()
        name.codePoints().forEach { point ->
            when {
                point < Char.MAX_VALUE.code && point.toChar() in FORBIDDEN -> kept.append(REPLACEMENT)
                isShown(point) -> kept.appendCodePoint(point)
            }
        }
        // Un point ou une espace à la fin, Android le retire de lui-même : le nom relu ne serait plus celui-ci.
        val trimmed = kept.toString().trimStart('.', ' ').trimEnd('.', ' ')
        if (trimmed.isEmpty()) return null
        val (stem, extension) = split(trimmed)
        return cut(stem, MAX_BYTES - extension.toByteArray().size) + extension
    }

    /** Vrai si [name] est celui d'un PDF : d'un document, beaucoup de fournisseurs ne savent pas dire le type. */
    fun isPdf(name: String): Boolean = name.endsWith(PDF_ENDING, ignoreCase = true)

    /** Le nom d'une sortie PDF : « nom de l'entrée – [suffix].pdf », ou « [suffix].pdf » si [input] ne donne pas de nom. */
    fun output(input: String?, suffix: String): String {
        val stem = input?.let(::safe)?.let(::withoutPdf).orEmpty()
        val ending = if (stem.isEmpty()) "$suffix.pdf" else " – $suffix.pdf"
        return cut(stem, MAX_BYTES - ending.toByteArray().size).trimEnd() + ending
    }

    /** [name], puis « nom (1).pdf » et la suite, la règle de MediaStore ; puis, tout pris, le nom daté de [now]. */
    fun candidates(name: String, now: LocalDateTime): Sequence<String> {
        val (stem, extension) = split(name)
        return sequenceOf(name) + (1 until ATTEMPTS).asSequence().map { "$stem ($it)$extension" } + dated(name, now)
    }

    /** « nom 2026-12-26 17-05-03.pdf » : ce qui reste quand tous les numéros sont pris. */
    fun dated(name: String, now: LocalDateTime): String {
        val (stem, extension) = split(name)
        return "$stem ${STAMP.format(now)}$extension"
    }

    private fun isShown(point: Int): Boolean = when (Character.getType(point).toByte()) {
        Character.CONTROL, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false
        Character.FORMAT -> JOINERS.any { it.code == point }
        else -> true
    }

    private fun withoutPdf(name: String): String = if (isPdf(name)) name.dropLast(PDF_ENDING.length) else name

    /** [name] et son extension, point compris ; vide si ce qui suit le dernier point n'en a pas l'air. */
    private fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0) name.substring(dot) else ""
        val real = extension.length in 2..MAX_EXTENSION + 1 && extension.drop(1).all(Char::isLetterOrDigit)
        return if (real) name.substring(0, dot) to extension else name to ""
    }

    /** Le début de [text] qui tient en [bytes] octets UTF-8, sans couper un caractère. */
    private fun cut(text: String, bytes: Int): String {
        var end = 0
        var size = 0
        while (end < text.length) {
            val next = text.offsetByCodePoints(end, 1)
            size += text.substring(end, next).toByteArray().size
            if (size > bytes) break
            end = next
        }
        return text.substring(0, end)
    }
}
