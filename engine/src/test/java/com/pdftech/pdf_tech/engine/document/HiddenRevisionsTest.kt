package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.IncrementalPdf.Companion.FREE
import com.pdftech.pdf_tech.engine.document.IncrementalPdf.Companion.row
import com.pdftech.pdf_tech.engine.document.IncrementalPdf.Companion.used
import org.junit.jupiter.api.Test

/**
 * Ce que dit la détection d'une révision cachée au PdfRenderer d'Android 11 à 15 (D-062, B.5, point 3), sur des PDF
 * écrits à la main : un fichier hybride dont l'objet 3 est membre du flux d'objets 10, puis un ajout en table classique
 * qui le redéfinit à sa position. Le jugement porte sur l'image : ce que PdfRenderer dessine.
 */
class HiddenRevisionsTest {
    @Test
    fun `a page whose rotation an update changes hides the revision`() {
        assertThat(detected(update(PAGE, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Rotate 90 >>")))
            .isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Des clés hors de la liste fermée des clés neutres : `/Group` change le rendu, une page qui change de type aussi. */
    @Test
    fun `a key outside the neutral ones, or a page that changes type, hides the revision`() {
        assertThat(detected(update(PAGE, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Group 7 0 R >>")))
            .isEqualTo(HiddenRevision.HIDDEN)
        assertThat(detected(update(PAGE, "<< /Type /Pages /Parent 2 0 R /MediaBox [0 0 612 792] >>")))
            .isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Ce que PdfRenderer ne dessine pas (D-028) : les annotations d'une page, une annotation, un champ. */
    @Test
    fun `what PdfRenderer does not draw hides nothing`() {
        assertThat(detected(update(PAGE, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots [5 0 R] >>")))
            .isEqualTo(HiddenRevision.NONE)
        assertThat(detected(update(ANNOTATION, ANNOTATION.replace("(a)", "(b)")))).isEqualTo(HiddenRevision.NONE)
        assertThat(detected(update("<< /FT /Tx /V (a) >>", "<< /FT /Tx /V (b) >>"))).isEqualTo(HiddenRevision.NONE)
    }

    @Test
    fun `a catalog hides a revision only by a key that is not neutral`() {
        val catalog = "<< /Type /Catalog /Pages 2 0 R >>"
        assertThat(detected(update(catalog, "<< /Type /Catalog /Pages 2 0 R /AcroForm 5 0 R >>")))
            .isEqualTo(HiddenRevision.NONE)
        assertThat(detected(update(catalog, "<< /Type /Catalog /Pages 4 0 R >>"))).isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Un objet d'un autre type compte, et une définition qui ne se lit pas aussi : rien ne dit qu'elle ne dessine rien. */
    @Test
    fun `any other object, or a definition that does not read, hides the revision`() {
        val font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        assertThat(detected(update(font, font.replace("Helvetica", "Courier")))).isEqualTo(HiddenRevision.HIDDEN)
        assertThat(detected(update(PAGE, "(pas un dictionnaire)"))).isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Le dictionnaire d'informations ne se dessine pas : nommé `/Info` par le trailer de l'ajout, il ne compte pas. */
    @Test
    fun `the Info dictionary of the trailer hides nothing`() {
        val older = "<< /Producer (A) >>"
        val newest = "<< /Producer (B) /ModDate (D:20261219) >>"
        assertThat(detected(update(older, newest, trailer = "/Info 3 0 R"))).isEqualTo(HiddenRevision.NONE)
        assertThat(detected(update(older, newest))).isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Un ajout qui libère l'objet ne le redéfinit pas : PdfRenderer n'a rien à cacher. */
    @Test
    fun `a free entry is no redefinition`() {
        assertThat(detected(update(PAGE, newest = null))).isEqualTo(HiddenRevision.NONE)
    }

    /**
     * Un membre qu'un ajout redéclare dans un autre flux d'objets compte ; dans le même, PdfRenderer y lit le membre que
     * lit PdfBox : rien ne se cache, quel que soit l'objet.
     */
    @Test
    fun `a member declared again in the same object stream hides nothing`() {
        assertThat(detected(redeclared(sameStream = true))).isEqualTo(HiddenRevision.NONE)
        assertThat(detected(redeclared(sameStream = false))).isEqualTo(HiddenRevision.HIDDEN)
    }

    /** Sous une chaîne de flux seuls, ou de tables seules, PdfRenderer montre chaque révision. */
    @Test
    fun `a chain without both a table and a stream hides nothing`() {
        val pdf = IncrementalPdf().obj(1, CATALOG).stream(10, objectStream(PAGE).first, objectStream(PAGE).second)
        pdf.stream(11, "/Type /XRef /Size 12 /Index [3 1] /W [1 2 1]", row(2, 10, 0))
        val older = pdf.offsetOf(11)
        pdf.obj(3, PAGE.replace(">>", "/Rotate 90 >>"))
        pdf.stream(12, "/Type /XRef /Size 13 /Index [3 1] /W [1 2 1] /Prev $older", row(1, pdf.offsetOf(3)))
        assertThat(detected(pdf.bytes(pdf.offsetOf(12)))).isEqualTo(HiddenRevision.NONE)

        val tables = IncrementalPdf().obj(1, CATALOG)
        assertThat(detected(tables.bytes(tables.table("0 2\n$FREE${used(tables.offsetOf(1))}", "/Size 2 /Root 1 0 R"))))
            .isEqualTo(HiddenRevision.NONE)
    }

    /** Ce qui ne se conclut pas : une chaîne cassée, un plafond d'entrées franchi, un flux qui coûte trop à décoder. */
    @Test
    fun `a broken chain, a ceiling crossed or a stream too costly to decode leave it unknown`() {
        val changed = PAGE.replace(">>", "/Rotate 90 >>")
        val file = update(PAGE, changed)
        val prev = Regex("/Prev (\\d+)").find(String(file, Charsets.ISO_8859_1))!!.groupValues[1]
        val broken = String(file, Charsets.ISO_8859_1).replace("/Prev $prev", "/Prev " + "1".padStart(prev.length, '0'))
        assertThat(detected(broken.toByteArray(Charsets.ISO_8859_1))).isEqualTo(HiddenRevision.UNKNOWN)

        assertThat(detected(file, ceiling = ENTRIES)).isEqualTo(HiddenRevision.HIDDEN)
        assertThat(detected(file, ceiling = ENTRIES - 1)).isEqualTo(HiddenRevision.UNKNOWN)

        val decoded = XREF_ROW_BYTES + objectStream(PAGE).second.size.toLong()
        assertThat(detected(file, decodedBytes = decoded)).isEqualTo(HiddenRevision.HIDDEN)
        assertThat(detected(file, decodedBytes = decoded - 1)).isEqualTo(HiddenRevision.UNKNOWN)
    }

    @Test
    fun `offers a checkpoint while it reads the entries`() {
        var checkpoints = 0
        val lines = (1..CHECKPOINTS * CHECKPOINT_ENTRIES).joinToString("") { FREE }
        val pdf = IncrementalPdf().obj(1, CATALOG)
        pdf.stream(11, "/Type /XRef /Size 12 /Index [3 1] /W [1 2 1]", row(1, pdf.offsetOf(1)))
        val start = pdf.table("0 ${CHECKPOINTS * CHECKPOINT_ENTRIES}\n$lines", "/Size 2 /Root 1 0 R /XRefStm ${pdf.offsetOf(11)}")
        val source = ArrayBytes(pdf.bytes(start))
        HiddenRevisions.of(source, StructureCheck.chain(source), Long.MAX_VALUE, DecodingBudget(Long.MAX_VALUE)) {
            checkpoints++
        }
        assertThat(checkpoints).isEqualTo(CHECKPOINTS)
    }

    private fun detected(bytes: ByteArray, ceiling: Long = Long.MAX_VALUE, decodedBytes: Long = Long.MAX_VALUE): HiddenRevision {
        val source = ArrayBytes(bytes)
        return HiddenRevisions.of(source, StructureCheck.chain(source), ceiling, DecodingBudget(decodedBytes)) {}
    }

    private companion object {
        const val CATALOG = "<< /Type /Catalog /Pages 2 0 R >>"
        const val PAGE = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"
        const val ANNOTATION = "<< /Type /Annot /Subtype /Text /Rect [0 0 10 10] /Contents (a) >>"

        /** Les entrées d'un [update] : celle de l'ajout, les quatre de la table hybride, celle de son flux. */
        const val ENTRIES = 6L

        /** Les octets décodés du flux de références d'un [update] : une ligne. */
        const val XREF_ROW_BYTES = 4L
        const val CHECKPOINT_ENTRIES = 4096
        const val CHECKPOINTS = 2

        /** Le flux d'objets dont l'objet 3, défini par [definition], est le seul membre : son dictionnaire, ses données. */
        fun objectStream(definition: String): Pair<String, ByteArray> {
            val header = "3 0 "
            return "/Type /ObjStm /N 1 /First ${header.length}" to "$header$definition".toByteArray(Charsets.ISO_8859_1)
        }

        /**
         * Un fichier hybride : sa table déclare les objets 1, 2 et 10 ; son flux de références, l'objet 3 membre du
         * flux d'objets 10, de définition [older]. Le fichier à compléter, et la position de la table.
         */
        fun hybrid(older: String): Pair<IncrementalPdf, Int> {
            val (dictionary, data) = objectStream(older)
            val pdf = IncrementalPdf()
                .obj(1, CATALOG)
                .obj(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .stream(10, dictionary, data)
            pdf.stream(11, "/Type /XRef /Size 12 /Index [3 1] /W [1 2 1]", row(2, 10, 0))
            return pdf to pdf.table(
                "0 3\n$FREE${used(pdf.offsetOf(1))}${used(pdf.offsetOf(2))}10 1\n${used(pdf.offsetOf(10))}",
                "/Size 12 /Root 1 0 R /XRefStm ${pdf.offsetOf(11)}",
            )
        }

        /**
         * Un [hybrid], puis un ajout en table classique : l'objet 3 redéfini à sa position par [newest] (nul : l'ajout
         * le déclare libre), le trailer de l'ajout portant aussi [trailer].
         */
        fun update(older: String, newest: String?, trailer: String = ""): ByteArray {
            val (pdf, hybrid) = hybrid(older)
            val entry = newest?.let { used(pdf.obj(3, it).offsetOf(3)) } ?: FREE
            return pdf.bytes(pdf.table("3 1\n$entry", "/Size 12 /Root 1 0 R /Prev $hybrid $trailer"))
        }

        /**
         * Un [hybrid] dont l'objet 3 est une police, puis un ajout hybride dont le flux de références le redéclare
         * membre du flux d'objets 10 ([sameStream]), ou du flux d'objets 20, où la police change.
         */
        fun redeclared(sameStream: Boolean): ByteArray {
            val font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
            val (pdf, hybrid) = hybrid(font)
            val (dictionary, data) = objectStream(font.replace("Helvetica", "Courier"))
            pdf.stream(20, dictionary, data)
            val (index, rows) = if (sameStream) "[3 1]" to row(2, 10) else "[3 1 20 1]" to row(2, 20) + row(1, pdf.offsetOf(20))
            pdf.stream(21, "/Type /XRef /Size 22 /Index $index /W [1 2 1]", rows)
            return pdf.bytes(pdf.table("0 0\n", "/Size 22 /Root 1 0 R /Prev $hybrid /XRefStm ${pdf.offsetOf(21)}"))
        }
    }
}
