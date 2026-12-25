package com.pdftech.pdf_tech.engine.text

import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.ResourceCache
import java.io.IOException

/** Ce que donne la lecture des mots d'une page : elle ne dit rien des autres, qui se lisent toujours. */
internal sealed interface PageReading {
    /** Ses mots, dans l'ordre du contenu ; aucun sur une page sans texte. */
    class Words(val words: List<PageWord>) : PageReading

    /** Elle porte plus de glyphes que le téléphone n'en peut tenir. */
    data object TooLarge : PageReading

    /**
     * PdfBox ne lit pas son contenu. Les mots d'avant l'erreur ne se rendent pas : un texte tronqué passerait pour
     * entier.
     */
    data object Unreadable : PageReading
}

/** Les mots des pages de [opened], une page à la fois, chacune de [maxGlyphs] glyphes au plus (D-062, D.1). */
internal class PageWords(private val opened: OpenedDocument, private val maxGlyphs: Int) {
    /**
     * Les mots de [page], une place de `PageTree` (D-056).
     *
     * [checkpoint] lève quand la lecture est annulée, et lève encore si on le rappelle : PdfBox, ou le filet des fichiers
     * mal formés, a pu avaler la première fois. L'annulation, un tas épuisé, une lecture abîmée et un manque de place ne
     * disent rien de la page : ils remontent ([OpenedDocument.checked]).
     */
    fun of(page: COSDictionary, checkpoint: () -> Unit): PageReading {
        val collector = GlyphCollector(maxGlyphs, checkpoint)
        val glyphs = opened.checked {
            DocumentOpener.orIfMalformed(null) {
                try {
                    collector.glyphsOf(PageWithCache(page, opened.document.resourceCache))
                } catch (expected: IOException) {
                    null
                }
            }
        }
        checkpoint()
        return when {
            collector.isFull -> PageReading.TooLarge
            glyphs == null -> PageReading.Unreadable
            else -> PageReading.Words(WordBreaker.words(glyphs))
        }
    }
}

/**
 * La page [page], ses ressources lues à travers [cache], celui de son document. Le seul constructeur public de `PDPage`
 * sur un dictionnaire n'en donne pas : chaque `Tf` relirait alors sa police entière. Le cache est à références douces,
 * qui cèdent avant un manque de mémoire.
 */
private class PageWithCache(page: COSDictionary, private val cache: ResourceCache?) : PDPage(page) {
    private val cached by lazy(LazyThreadSafetyMode.NONE) {
        super.getResources()?.let { PDResources(it.cosObject, cache) }
    }

    override fun getResources(): PDResources? = cached
}
