package com.pdftech.pdf_tech.engine.document

import android.content.Context
import com.tom_roush.fontbox.FontBoxFont
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.font.CIDFontMapping
import com.tom_roush.pdfbox.pdmodel.font.FontMapper
import com.tom_roush.pdfbox.pdmodel.font.FontMappers
import com.tom_roush.pdfbox.pdmodel.font.FontMapping
import com.tom_roush.pdfbox.pdmodel.font.PDCIDSystemInfo
import com.tom_roush.pdfbox.pdmodel.font.PDFontDescriptor

/** Ce que PdfBox demande avant tout usage dans un processus. */
internal object PdfBoxSetup {
    /** Ses ressources, lues dans les `assets` de l'appli [context], et sa police de secours ([FallbackFont]). */
    fun init(context: Context) {
        PDFBoxResourceLoader.init(context.applicationContext)
        FontMappers.set(FallbackFont)
    }
}

/**
 * La seule police que PdfBox emploie à la place d'une police qu'un fichier nomme sans l'incorporer : Liberation Sans, sa
 * police de dernier recours, qu'il met déjà dans l'APK (D-036).
 *
 * Laissé à lui-même, PdfBox lit pour la première d'entre elles toutes les polices de `/system/fonts`, sans point
 * d'annulation (`FileSystemFontProvider`, bytecode de PdfBox-Android 2.0.27.0) ; et ce qu'il en tire change d'un
 * téléphone à l'autre (D-062, D.2.1).
 */
private object FallbackFont : FontMapper {
    private const val PATH = "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf"

    private val font: TrueTypeFont by lazy {
        val stream = checkNotNull(PDFBoxResourceLoader.getStream(PATH)) { "police de secours absente de l'APK" }
        stream.use { TTFParser().parse(it) }
    }

    override fun getTrueTypeFont(name: String?, descriptor: PDFontDescriptor?) = FontMapping(font, true)

    override fun getFontBoxFont(name: String?, descriptor: PDFontDescriptor?) = FontMapping<FontBoxFont>(font, true)

    override fun getCIDFont(name: String?, descriptor: PDFontDescriptor?, characters: PDCIDSystemInfo?) =
        CIDFontMapping(null, font, true)
}
