package com.pdftech.pdf_tech.engine.document

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.OperatorName
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.font.FontMappers
import com.tom_roush.pdfbox.pdmodel.font.encoding.GlyphList
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Modifier
import kotlin.concurrent.thread

/** Les tables statiques de PdfBox, vidées entre deux tâches (D-062, D.2.1), et sa police de secours (D-036). */
class PdfBoxCachesTest {
    @Before
    fun setUp() {
        PdfBoxSetup.init(InstrumentationRegistry.getInstrumentation().targetContext)
        PdfBoxCaches.parsing {}
        PdfBoxCaches.clear()
    }

    @Test
    fun everyTableAContentFillsIsEmptied() {
        PdfBoxCaches.parsing {
            Operator.getOperator("zz")
            COSName.getPDFName("zz")
            StaticTables.glyphLists.forEach { it.toUnicode("uni0041") }
            predefinedCMap("UniJIS-UTF16-H")
        }
        assertThat(StaticTables.operators.keys).contains("zz")
        assertThat(StaticTables.names.keys).isNotEmpty()
        assertThat(StaticTables.predefinedCMaps.keys).contains("UniJIS-UTF16-H")
        StaticTables.unlistedGlyphs.forEach { assertThat(it.keys).contains("uni0041") }

        PdfBoxCaches.clear()

        assertThat(StaticTables.operators.keys).doesNotContain("zz")
        assertThat(StaticTables.names.keys).isEmpty()
        assertThat(StaticTables.predefinedCMaps).isEmpty()
        StaticTables.unlistedGlyphs.forEach { assertThat(it).isEmpty() }
    }

    /**
     * `AppearanceGeneratorHelper` garde `BMC` et `EMC`, et les cherche par identité. `BI` et `ID` ne sont dans aucune table :
     * ils portent leur image, et PdfBox les crée à chaque fois.
     */
    @Test
    fun theOperatorsOfTheNormAreTheSameAfterwards() {
        val names = OperatorName::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertThat(names).hasSize(STANDARD_OPERATORS)
        val shared = names - setOf(OperatorName.BEGIN_INLINE_IMAGE, OperatorName.BEGIN_INLINE_IMAGE_DATA)
        val before = PdfBoxCaches.parsing { shared.map(Operator::getOperator) }

        PdfBoxCaches.clear()

        assertThat(names.filterNot(PdfBoxCaches::isStandard)).isEmpty()
        shared.zip(before).forEach { (name, operator) ->
            assertWithMessage(name).that(Operator.getOperator(name)).isSameInstanceAs(operator)
        }
    }

    /** `Operator.getOperator` range un opérateur puis le relit : oublié entre les deux, il serait nul. */
    @Test
    fun aContentBeingReadKeepsItsOperatorsUntilTheNextTime() {
        PdfBoxCaches.parsing {
            Operator.getOperator("zz")

            thread { PdfBoxCaches.clear() }.join()

            assertThat(StaticTables.operators.keys).contains("zz")
        }

        PdfBoxCaches.clear()

        assertThat(StaticTables.operators.keys).doesNotContain("zz")
    }

    /** Des polices que porte `/system/fonts` : PdfBox, laissé à lui-même, les y lirait toutes pour les trouver. */
    @Test
    fun aFontThatIsNotEmbeddedIsReplacedByTheOneOfTheApk() {
        listOf("NotoSerif", "Roboto-Regular", "Helvetica", "Inconnue").forEach { name ->
            val mapping = FontMappers.instance().getFontBoxFont(name, null)

            assertWithMessage(name).that(mapping.font.name).isEqualTo("LiberationSans")
            assertWithMessage(name).that(mapping.isFallback).isTrue()
        }
    }

    /** Ce que fait PdfBox d'une police qui nomme une CMap prédéfinie ; sa classe n'est pas publique. */
    private fun predefinedCMap(name: String) {
        Class.forName("com.tom_roush.pdfbox.pdmodel.font.CMapManager")
            .getDeclaredMethod("getPredefinedCMap", String::class.java)
            .apply { isAccessible = true }
            .invoke(null, name)
    }

    private companion object {
        const val STANDARD_OPERATORS = 73
    }
}

/** Les tables privées de PdfBox que [PdfBoxCaches] vide, relues sans passer par lui. */
internal object StaticTables {
    val names = table(COSName::class.java, "nameMap")
    val operators = table(Operator::class.java, "operators")
    val predefinedCMaps = table(Class.forName("com.tom_roush.pdfbox.pdmodel.font.CMapManager"), "CMAP_CACHE")
    val glyphLists = listOf(
        GlyphList.getAdobeGlyphList(),
        GlyphList.getZapfDingbats(),
        read(checkNotNull(PDFTextStripper::class.java.superclass), "GLYPHLIST", null) as GlyphList,
    )
    val unlistedGlyphs = glyphLists.map { table(GlyphList::class.java, "uniNameToUnicodeCache", it) }

    private fun table(type: Class<*>, field: String, owner: Any? = null) = read(type, field, owner) as Map<*, *>

    private fun read(type: Class<*>, field: String, owner: Any?): Any =
        checkNotNull(type.getDeclaredField(field).apply { isAccessible = true }.get(owner))
}
