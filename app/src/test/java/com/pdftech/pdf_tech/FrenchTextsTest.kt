package com.pdftech.pdf_tech

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Une espace ordinaire laisserait un guillemet seul en bout de ligne, ou un point d'interrogation au début de la suivante. */
class FrenchTextsTest {
    @Test
    fun `the punctuation holds to its word`() {
        val texts = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values-fr/strings.xml"))
        val all = listOf("string", "item").flatMap { tag ->
            val nodes = texts.getElementsByTagName(tag)
            List(nodes.length) { (nodes.item(it) as Element).textContent }
        }

        assertThat(all).isNotEmpty()
        assertThat(all.filter { LOOSE.containsMatchIn(it) }).isEmpty()
    }

    private companion object {
        val LOOSE = Regex("« | [»:;?!]")
    }
}
