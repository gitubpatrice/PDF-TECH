package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.tom_roush.pdfbox.cos.COSDictionary
import java.io.IOException

/**
 * Ce qui se lit d'une page : ses mots, dans l'ordre du contenu, et s'ils y sont tous. Une page abîmée, ou plus chargée
 * que le téléphone n'en peut tenir, garde les mots lus avant l'arrêt ; [isComplete] est faux, et qui les emploie le dit :
 * une recherche ne peut pas répondre « absent » d'une page qu'elle n'a pas lue en entier.
 */
internal class PageReading(val placed: List<PlacedWord>, val isComplete: Boolean) {
    /** Les mots tels que l'appli les reçoit. */
    val words: List<PageWord> get() = placed.map(PlacedWord::word)
}

/** Les mots des pages de [opened], une page à la fois, chacune de [maxCharacters] caractères au plus (D-062, D.1). */
internal class PageWords(private val opened: OpenedDocument, private val maxCharacters: Int) {
    /**
     * Les mots de [page], une place de `PageTree` (D-056).
     *
     * [checkpoint] lève quand la lecture est annulée, et lève encore si on le rappelle : PdfBox, ou le filet des fichiers
     * mal formés, a pu avaler la première fois. L'annulation, un tas épuisé et un disque plein ne disent rien de la page :
     * ils remontent. Le plafond de la mémoire de travail, si : la page s'arrête là, et la suivante se lit
     * ([OpenedDocument.reading]).
     */
    fun of(page: COSDictionary, checkpoint: () -> Unit): PageReading {
        val collector = GlyphCollector(opened, ContentBudget(maxCharacters), checkpoint)
        val finished = try {
            PdfBoxCaches.parsing { opened.reading { reads(collector, page) } }
        } catch (expected: TooLargeException) {
            false
        }
        checkpoint()
        return PageReading(WordBreaker.words(collector.glyphs()), isComplete = finished && !collector.hasSkipped)
    }

    /** Vrai si [collector] a lu [page] jusqu'au bout. */
    private fun reads(collector: GlyphCollector, page: COSDictionary): Boolean = DocumentOpener.orIfMalformed(false) {
        try {
            collector.read(page)
            true
        } catch (expected: IOException) {
            false
        }
    }
}
