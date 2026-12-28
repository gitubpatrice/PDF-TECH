package com.pdftech.pdf_tech.architecture

import java.io.File

/** Ce qui ouvre et ferme un littéral sur plusieurs lignes. */
private const val RAW = "\"\"\""

/**
 * Le texte d'un fichier Kotlin, pour ce que le bytecode ne garde pas (D-064, B5 à B7) : ses [literals], et son [code],
 * sans commentaires et chaque littéral réduit à `""`.
 */
class KotlinSource(text: String) {
    val literals = mutableListOf<String>()
    val code: String = Reader(text, literals).code()

    companion object {
        /** Chaque fichier Kotlin sous [folder], par son chemin à partir de lui. */
        fun allIn(folder: File): Map<String, KotlinSource> {
            check(folder.isDirectory) { "dossier de sources introuvable : ${folder.absolutePath}" }
            return folder.walkTopDown()
                .filter { it.extension == "kt" }
                .associate { it.relativeTo(folder).invariantSeparatorsPath to read(it) }
        }

        private fun read(file: File) = try {
            KotlinSource(file.readText())
        } catch (lost: StringIndexOutOfBoundsException) {
            throw IllegalStateException("source que ce lecteur ne sait pas lire : $file", lost)
        }
    }

    /** Une lecture de gauche à droite ; un littéral peut contenir du code (`"${…}"`), qui peut contenir un littéral. */
    private class Reader(private val text: String, private val literals: MutableList<String>) {
        private var at = 0

        /** Le code jusqu'à la fin, ou jusqu'à l'accolade qui ferme le modèle où il se trouve ([inTemplate]). */
        fun code(inTemplate: Boolean = false): String = buildString {
            var depth = 0
            while (at < text.length) {
                when {
                    text.startsWith("//", at) -> at = text.indexOf('\n', at).orEnd()
                    text.startsWith("/*", at) -> skipComment()
                    text.startsWith(RAW, at) -> append(literal(RAW))
                    text[at] == '"' -> append(literal("\""))
                    text[at] == '\'' -> skipCharacter()
                    inTemplate && text[at] == '}' && depth == 0 -> return@buildString
                    else -> {
                        if (text[at] == '{') depth++
                        if (text[at] == '}') depth--
                        append(text[at++])
                    }
                }
            }
        }

        /** Un commentaire de Kotlin peut en contenir un autre. */
        private fun skipComment() {
            var depth = 0
            do {
                when {
                    text.startsWith("/*", at) -> depth++.also { at += 2 }
                    text.startsWith("*/", at) -> depth--.also { at += 2 }
                    else -> at++
                }
            } while (depth > 0 && at < text.length)
        }

        private fun skipCharacter() {
            at++
            while (text[at] != '\'') at += if (text[at] == '\\') 2 else 1
            at++
        }

        private fun literal(quote: String): String {
            at += quote.length
            val content = StringBuilder()
            while (!text.startsWith(quote, at)) {
                when {
                    quote != RAW && text[at] == '\\' -> content.append(text, at, at + 2).also { at += 2 }
                    text.startsWith("\${", at) -> {
                        at += 2
                        content.append("\${").append(code(inTemplate = true)).append('}')
                        at++
                    }
                    else -> content.append(text[at++])
                }
            }
            at += quote.length
            // `"""dit "oui""""` : fermé par les trois derniers guillemets, les autres sont du texte.
            while (quote == RAW && at < text.length && text[at] == '"') content.append(text[at++])
            literals += content.toString()
            return "\"\""
        }

        private fun Int.orEnd() = if (this < 0) text.length else this
    }
}
