package com.pdftech.pdf_tech.engine.overlay

import com.google.common.truth.Truth.assertThat
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import org.junit.jupiter.api.Test

/** Ce qui se dessine des annotations d'une page, et dans quel ordre (D-062, D.4, points 3 et 4), sur des objets COS. */
class ShownAppearancesTest {

    @Test
    fun `fields are drawn after everything else, each group in the order of the page`() {
        val annotations = listOf("Widget", "Highlight", "Widget", "Ink").map { annotation(it, form()) }

        val expected = listOf(1, 3, 0, 2).map { annotations[it].normal() }
        assertThat(shown(annotations)).containsExactlyElementsIn(expected).inOrder()
    }

    @Test
    fun `fields are left to a platform that draws them itself`() {
        val annotations = listOf("Widget", "Highlight").map { annotation(it, form()) }

        assertThat(shown(annotations, withFields = false)).containsExactly(annotations[1].normal())
    }

    @Test
    fun `what is hidden, not for the screen, or a popup is not drawn`() {
        val hidden = annotation("Ink", form()).with(COSName.F, COSInteger.get(4 + 2))
        val noView = annotation("Ink", form()).with(COSName.F, COSInteger.get(4 + 32))
        val printed = annotation("Ink", form()).with(COSName.F, COSInteger.get(4))

        assertThat(shown(listOf(hidden, noView, annotation("Popup", form()), printed))).containsExactly(printed.normal())
    }

    /** Une annotation qui ne se lit pas ne fait manquer qu'elle. */
    @Test
    fun `what does not read as an annotation is skipped alone`() {
        val before = annotation("Ink", form())
        val after = annotation("Ink", form())
        val broken = listOf(
            COSInteger.get(7),
            COSDictionary(),
            annotation("Ink", COSInteger.get(7)),
            annotation("Ink", form()).with(COSName.RECT, numbers(1, 2, 3)),
            annotation("Ink", form().with(COSName.BBOX, COSInteger.get(7))),
        )

        assertThat(shown(listOf(before) + broken + after)).containsExactly(before.normal(), after.normal()).inOrder()
        assertThat(ShownAppearances.of(COSDictionary(), withFields = true, NO_CEILING) {}).isEmpty()
    }

    @Test
    fun `the state shown is the one named, then the value of the field or of its parent, then Off`() {
        val yes = form()
        val off = form()
        val states = { COSDictionary().with(COSName.getPDFName("Yes"), yes).with(COSName.getPDFName("Off"), off) }
        val box = { annotation("Widget", states()) }
        val valued = { value: COSBase -> COSDictionary().with(COSName.V, value) }

        assertThat(shown(listOf(box().with(COSName.AS, name("Yes"))))).containsExactly(yes)
        assertThat(shown(listOf(box().with(COSName.AS, name("Off")).with(COSName.V, name("Yes"))))).containsExactly(off)
        assertThat(shown(listOf(box().with(COSName.V, COSString("Yes"))))).containsExactly(yes)
        assertThat(shown(listOf(box().with(COSName.PARENT, valued(name("Yes")))))).containsExactly(yes)
        assertThat(shown(listOf(box().with(COSName.V, name("Autre"))))).containsExactly(off)
        assertThat(shown(listOf(box()))).containsExactly(off)
        assertThat(shown(listOf(box().with(COSName.AS, name("Autre"))))).isEmpty()
    }

    @Test
    fun `the optional content of the annotation comes with its appearance`() {
        val layer = COSDictionary()
        val annotations = listOf(annotation("Ink", form()).with(COSName.OC, layer), annotation("Ink", form()))

        val found = ShownAppearances.of(page(annotations), withFields = true, NO_CEILING) {}

        assertThat(found.map(ShownAppearance::optionalContent)).containsExactly(layer, null).inOrder()
    }

    /** Un `/Annots` de quelques kilooctets peut citer des millions de fois la même annotation : la lecture s'arrête au plafond. */
    @Test
    fun `the reading stops at the first appearance beyond the ceiling`() {
        val square = annotation("Square", form())
        val field = annotation("Widget", form())
        var read = 0

        val annotations = listOf(field, COSDictionary()) + List(1_000) { square }
        val found = ShownAppearances.of(page(annotations), withFields = true, most = 2) { read++ }

        assertThat(found.map(ShownAppearance::form)).containsExactly(square.normal(), square.normal(), field.normal()).inOrder()
        assertThat(read).isEqualTo(4)
    }

    @Test
    fun `the checkpoint is read at each annotation`() {
        var read = 0

        ShownAppearances.of(page(List(3) { annotation("Ink", form()) }), withFields = true, NO_CEILING) { read++ }

        assertThat(read).isEqualTo(3)
    }

    private fun shown(annotations: List<COSBase>, withFields: Boolean = true): List<COSStream> =
        ShownAppearances.of(page(annotations), withFields, NO_CEILING) {}.map(ShownAppearance::form)

    private fun page(annotations: List<COSBase>) =
        COSDictionary().with(COSName.ANNOTS, COSArray().apply { annotations.forEach(::add) })

    private fun annotation(subtype: String, normal: COSBase) = COSDictionary()
        .with(COSName.SUBTYPE, name(subtype))
        .with(COSName.RECT, numbers(10, 10, 20, 20))
        .with(COSName.AP, COSDictionary().with(COSName.N, normal))

    private fun COSDictionary.normal() = (getDictionaryObject(COSName.AP) as COSDictionary).getDictionaryObject(COSName.N)

    private fun form() = COSStream().with(COSName.BBOX, numbers(0, 0, 10, 10))

    private fun numbers(vararg values: Long) = COSArray().apply { values.forEach { add(COSInteger.get(it)) } }

    private fun name(name: String) = COSName.getPDFName(name)

    private fun <T : COSDictionary> T.with(key: COSName, value: COSBase): T = apply { setItem(key, value) }

    private companion object {
        const val NO_CEILING = Int.MAX_VALUE
    }
}
