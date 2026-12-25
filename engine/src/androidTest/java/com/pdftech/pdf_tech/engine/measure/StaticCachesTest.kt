package com.pdftech.pdf_tech.engine.measure

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.service.ProofExport
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.font.encoding.GlyphList
import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * Ce que coûtent les caches statiques de PdfBox au plus haut (D-062, C.3.4) : la bibliothèque les remplit en lisant des
 * polices, et ne les vide jamais. Ceux-ci sont bornés par ce qu'elle porte : ses CMap prédéfinies, les métriques des 14
 * polices standard et ses listes de glyphes, tous chargés ici, l'un après l'autre. Le tas se lit après le
 * ramasse-miettes, avant et après chacun : la différence reste prise tant que `:pdf` vit. Les tables que le fichier
 * remplit à son choix ne se mesurent pas : elles se vident (`PdfBoxCaches`).
 *
 * Sur demande (`-e mesures 1`) ; un tas ne dépend pas de la compilation, l'APK peut être debuggable. Le résultat
 * s'exporte dans `partie-e/caches/`. Les classes de PdfBox ne sont pas publiques : elles s'appellent par réflexion.
 */
class StaticCachesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theStaticCachesAtTheirFullest() {
        Measures.assumeAsked()
        PDFBoxResourceLoader.init(context)
        val summary = JSONObject()

        val glyphs = grownBy { GlyphList.getAdobeGlyphList() to GlyphList.getZapfDingbats() }
        val metrics = grownBy { STANDARD_FONTS.forEach { invoke("Standard14Fonts", "getAFM", it) } }
        val names = checkNotNull(context.assets.list(CMAPS)).toList()
        val maps = grownBy { names.forEach { invoke("CMapManager", "getPredefinedCMap", it) } }

        summary.put("glyph_lists_bytes", glyphs).put("standard_metrics_bytes", metrics)
            .put("cmaps", names.size).put("cmaps_bytes", maps)
        val run = ProofExport.run(context, "caches").apply { mkdirs() }
        File(run, "resume.json").writeText(summary.toString(1))
        assertThat(names).isNotEmpty()
        assertWithMessage("CMap gardées").that(cached("CMapManager", "CMAP_CACHE")).isEqualTo(names.size)
        assertWithMessage("métriques gardées").that(cached("Standard14Fonts", "FONTS")).isAtLeast(STANDARD_FONTS.size)
    }

    /** Ce que [load] a ajouté au tas, une fois ramassé ce qui n'est plus tenu. */
    private fun grownBy(load: () -> Unit): Long {
        val before = heldBytes()
        load()
        return heldBytes() - before
    }

    // ExplicitGarbageCollectionCall : seul ce qui reste tenu se mesure.
    @Suppress("ExplicitGarbageCollectionCall")
    private fun heldBytes(): Long {
        val runtime = Runtime.getRuntime()
        repeat(COLLECTIONS) {
            runtime.gc()
            System.runFinalization()
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    /** L'appel statique [method] de la classe [name] des polices de PdfBox, sur [argument]. */
    private fun invoke(name: String, method: String, argument: String): Any = checkNotNull(
        fontClass(name).getDeclaredMethod(method, String::class.java).apply { isAccessible = true }.invoke(null, argument),
    ) { "$name.$method($argument) ne rend rien" }

    /** Combien d'entrées garde la table statique [field] de la classe [name]. */
    private fun cached(name: String, field: String): Int =
        (fontClass(name).getDeclaredField(field).apply { isAccessible = true }.get(null) as Map<*, *>).size

    private fun fontClass(name: String): Class<*> = Class.forName("com.tom_roush.pdfbox.pdmodel.font.$name")

    private companion object {
        const val COLLECTIONS = 3
        const val CMAPS = "com/tom_roush/fontbox/resources/cmap"
        val STANDARD_FONTS = listOf(
            "Courier", "Courier-Bold", "Courier-BoldOblique", "Courier-Oblique",
            "Helvetica", "Helvetica-Bold", "Helvetica-BoldOblique", "Helvetica-Oblique",
            "Times-Roman", "Times-Bold", "Times-BoldItalic", "Times-Italic",
            "Symbol", "ZapfDingbats",
        )
    }
}
