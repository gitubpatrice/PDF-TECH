package com.pdftech.pdf_tech.engine.document

/**
 * Ce que donne la lecture d'une définition d'objet sans PdfBox ([ObjectDefinitions]), pour juger une révision que le
 * PdfRenderer d'Android 11 à 15 cache (D-062, B.5, point 3).
 */
internal sealed interface Definition {
    /** Un dictionnaire, ses valeurs en jetons ([PdfScanner.dictionaryTokens]). */
    class Dictionary(val entries: Map<String, List<String>>) : Definition

    /** Pas un dictionnaire, mal formé, ou absent de son flux d'objets : une définition qui ne se lit pas. */
    data object Unreadable : Definition

    /** Son flux d'objets se décode au-delà de la borne : elle ne se juge pas. */
    data object TooCostly : Definition
}

/**
 * Les définitions d'un objet, lues dans les octets du fichier comme la passe d'avant PdfBox les lit (D-062, B.5,
 * point 3) : écrite à une position (une entrée de type 1), ou membre d'un flux d'objets (de type 2, ISO 32000-1
 * §7.5.7).
 */
// ReturnCount : une lecture de syntaxe s'arrête à la première valeur qui ne va pas, par un retour, comme celle de
// `StructureCheck`.
@Suppress("ReturnCount")
internal object ObjectDefinitions {
    /**
     * L'objet écrit en [offset] de [source] : `N G obj`, puis son dictionnaire.
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun filed(source: ByteSource, offset: Long): Definition {
        val scanner = PdfScanner(source, offset)
        scanner.skipBlanks(comments = false)
        if (!scanner.objectHeader()) return Definition.Unreadable
        scanner.skipBlanks()
        return scanner.dictionaryTokens()?.let(Definition::Dictionary) ?: Definition.Unreadable
    }

    /**
     * L'objet [number], membre du flux d'objets écrit en [stream] de [source] : en tête de ses données décodées, `/N`
     * paires « numéro, position », la position comptée depuis `/First`. Les données se décodent comme celles d'un flux
     * de références ([XrefStreamEntries.decoded]), au plus ce qui reste à [budget], et [STREAM_HEAP_BYTES].
     *
     * @throws java.io.IOException les octets de [source] ne se lisent pas.
     */
    fun stored(source: ByteSource, stream: Long, number: Long, budget: DecodingBudget): Definition {
        val scanner = PdfScanner(source, stream)
        scanner.skipBlanks(comments = false)
        if (!scanner.objectHeader()) return Definition.Unreadable
        scanner.skipBlanks()
        val dictionary = scanner.dictionary()?.takeIf { it[TYPE] == PdfValue.Name(OBJECT_STREAM) }
            ?: return Definition.Unreadable
        val members = (dictionary[N] as? PdfValue.Integer)?.value ?: return Definition.Unreadable
        val first = (dictionary[FIRST] as? PdfValue.Integer)?.value ?: return Definition.Unreadable
        val data = scanner.streamData() ?: return Definition.Unreadable
        return when (val decoded = XrefStreamEntries.decoded(source, dictionary, data, budget, STREAM_HEAP_BYTES)) {
            is DecodedData.Decoded -> member(ArrayBytes(decoded.bytes), members, first, number)
            DecodedData.NotFollowed -> Definition.Unreadable
            DecodedData.DecodesTooMuch -> Definition.TooCostly
        }
    }

    /** Le membre [number] des données décodées [data], d'en-tête de [members] paires, d'objets à partir de [first]. */
    private fun member(data: ByteSource, members: Long, first: Long, number: Long): Definition {
        val header = PdfScanner(data, 0)
        var left = members
        while (left-- > 0) {
            header.skipBlanks()
            val member = header.integer() ?: return Definition.Unreadable
            header.skipBlanks()
            val at = header.integer() ?: return Definition.Unreadable
            if (member == number) {
                val scanner = PdfScanner(data, first + at)
                scanner.skipBlanks()
                return scanner.dictionaryTokens()?.let(Definition::Dictionary) ?: Definition.Unreadable
            }
        }
        return Definition.Unreadable
    }

    /**
     * Ce qu'un flux d'objets peut tenir dans le tas, décodé : au-delà, la définition coûte trop. La borne de décodage de
     * la chaîne est celle de la mémoire de travail, sur le disque : des centaines de Mio, qu'un flux d'objets piégé
     * remplirait. Le plus gros du corpus et du corpus réel décode 34 Kio (un Word hybride, mesuré le 2026-12-20).
     */
    const val STREAM_HEAP_BYTES = 1024 * 1024

    private const val TYPE = "Type"
    private const val OBJECT_STREAM = "ObjStm"
    private const val N = "N"
    private const val FIRST = "First"
}
