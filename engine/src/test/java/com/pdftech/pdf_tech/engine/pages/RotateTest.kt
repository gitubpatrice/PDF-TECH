package com.pdftech.pdf_tech.engine.pages

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.Verdict
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.RecordingScope
import com.pdftech.pdf_tech.engine.write.Edit
import com.pdftech.pdf_tech.engine.write.RecordedSaveScope
import com.pdftech.pdf_tech.engine.write.SavePlan
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * [Rotate], Pivoter (D-060, décision 6) : la rotation demandée s'ajoute à celle que la page affiche, lue comme PDFium,
 * et s'écrit sur la page seule, un entier dans [0, 360). Une page désignée deux fois tourne une fois ; toutes les
 * rotations sont lues avant d'en écrire une. Sur un vrai document, l'ajout incrémental n'écrit que les pages.
 */
class RotateTest {

    @TempDir
    lateinit var folder: File

    /** Affichées 0, 90, 90 (`/Rotate 100`), 270 (`-90`) et 270 : chaque rotation demandée s'y ajoute. */
    @Test
    fun `each page turns by the request, added to the rotation it displays`() {
        val rotates = listOf(0, 90, 100, -90, 270)
        val expected = mapOf(
            Rotation.QUARTER to listOf(90, 180, 180, 0, 0),
            Rotation.HALF to listOf(180, 270, 270, 90, 90),
            Rotation.THREE_QUARTERS to listOf(270, 0, 0, 180, 180),
        )

        expected.forEach { (rotation, turned) ->
            PDDocument().use { document ->
                val pages = rotates.map { rotate -> page(document).apply { setInt(COSName.ROTATE, rotate) } }

                Rotate(rotation).modify(document, RecordingScope())

                assertWithMessage("$rotation").that(pages.map(::writtenRotation)).containsExactlyElementsIn(turned).inOrder()
            }
        }
    }

    @Test
    fun `an inherited rotation becomes the page's own, and its ancestors do not change`() {
        PDDocument().use { document ->
            val pages = List(PAGES) { page(document) }
            val root = document.pages.cosObject.apply { setInt(COSName.ROTATE, QUARTER) }

            Rotate(Rotation.HALF).modify(document, RecordingScope())

            assertThat(pages.map(::writtenRotation)).containsExactly(270, 270, 270)
            assertThat(root.getInt(COSName.ROTATE)).isEqualTo(QUARTER)
        }
    }

    /** Un réel, `90.5`, s'affiche à 90° : la page reçoit l'entier 180. */
    @Test
    fun `the page always receives an integer`() {
        PDDocument().use { document ->
            val page = page(document).apply { setItem(COSName.ROTATE, COSFloat(90.5f)) }

            Rotate(Rotation.QUARTER).modify(document, RecordingScope())

            assertThat(writtenRotation(page)).isEqualTo(180)
        }
    }

    /** Une page que `/Kids` désigne deux fois occupe deux places, comme PdfRenderer l'affiche, mais ne tourne qu'une fois. */
    @Test
    fun `a page designated twice turns once`() {
        PDDocument().use { document ->
            val page = page(document)
            kidsOf(document).add(page)
            document.pages.cosObject.setInt(COSName.COUNT, 2)

            Rotate(Rotation.QUARTER).modify(document, RecordingScope())

            assertThat(writtenRotation(page)).isEqualTo(QUARTER)
        }
    }

    /**
     * La seconde page a pour `/Parent` la première, à 90° : elle affiche 90°. Lue après que la première a tourné, elle
     * en hériterait 180°, et finirait à 270°.
     */
    @Test
    fun `every rotation is read before any is written`() {
        PDDocument().use { document ->
            val first = page(document).apply { setInt(COSName.ROTATE, QUARTER) }
            val second = page(document).apply { setItem(COSName.PARENT, first) }

            Rotate(Rotation.QUARTER).modify(document, RecordingScope())

            assertThat(writtenRotation(first)).isEqualTo(180)
            assertThat(writtenRotation(second)).isEqualTo(180)
        }
    }

    @Test
    fun `it reports its progress page by page, to a fixed total`() {
        PDDocument().use { document ->
            repeat(PAGES) { page(document) }
            val scope = RecordingScope()

            Rotate(Rotation.QUARTER).modify(document, scope)

            assertThat(scope.progress).containsExactly(1 to PAGES, 2 to PAGES, 3 to PAGES).inOrder()
            // Les enfants de l'arbre, puis chaque page lue, puis chaque page tournée.
            assertThat(scope.checkpoints).isEqualTo(3 * PAGES)
        }
    }

    /** Annulé pendant la lecture des rotations : aucune page n'a tourné. Pendant l'écriture : il s'arrête là. */
    @Test
    fun `a cancellation stops it at the next page`() {
        PDDocument().use { document ->
            val pages = List(PAGES) { page(document) }

            assertThrows<JobCancelledException> { Rotate(Rotation.QUARTER).modify(document, RecordingScope(PAGES + 2)) }
            assertThat(pages.map { it.getItem(COSName.ROTATE) }).containsExactly(null, null, null)

            val scope = RecordingScope(2 * PAGES + 2)
            assertThrows<JobCancelledException> { Rotate(Rotation.QUARTER).modify(document, scope) }
            assertThat(pages.map { it.getItem(COSName.ROTATE) }).containsExactly(COSInteger.get(90), null, null)
            assertThat(scope.progress).containsExactly(1 to PAGES)
        }
    }

    /** Ce qu'il annonce : les pages distinctes, par identité, et 32 octets pour chacune (D-060, décision 7). */
    @Test
    fun `its revision announces each distinct page, and 32 bytes for each`() {
        PDDocument().use { document ->
            val first = page(document)
            val second = page(document)
            kidsOf(document).add(first)

            val revision = Rotate(Rotation.QUARTER).revision(document) {}

            assertThat(revision.touched).containsExactly(first, second).inOrder()
            assertThat(revision.addedBytes).isEqualTo(2 * ROTATE_BYTES)
        }
    }

    /**
     * Sur un document lu, avec un nœud à `/Rotate 90`, une page en `/Rotate 100` et un `/Info` : l'enregistrement
     * incrémental vérifie que la modification n'a fait écrire que ce que l'outil annonçait (sinon il lève), et la sortie
     * relue a ses deux pages à 180°, son nœud et son `/Info` intacts.
     */
    @Test
    fun `an incremental save of its change writes only the pages`() {
        val input = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /Rotate 90 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
            .put(4, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Rotate 100 >>")
            .put(5, "<< /Producer (essai) >>")
            .write(File(folder, "rotations.pdf"), trailer = "/Info 5 0 R")
        val output = ByteArrayOutputStream()

        TestOpenings.opened(input, folder).use { opened ->
            val tool = Rotate(Rotation.QUARTER)
            val edit = Edit(tool.revision(opened.document) {}) { tool.modify(it, RecordingScope()) }
            SavePlan.save(opened, Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms()), edit, output, RecordedSaveScope())
        }

        PDDocument.load(output.toByteArray()).use { saved ->
            assertThat(saved.pages.map { writtenRotation(it.cosObject) }).containsExactly(180, 180)
            assertThat(saved.pages.cosObject.getInt(COSName.ROTATE)).isEqualTo(QUARTER)
            assertThat(saved.documentInformation.producer).isEqualTo("essai")
        }
    }

    /** Une page neuve de [document], au bout de son arbre. */
    private fun page(document: PDDocument): COSDictionary = PDPage().also(document::addPage).cosObject

    private fun kidsOf(document: PDDocument) = document.pages.cosObject.getDictionaryObject(COSName.KIDS) as COSArray

    /** Le `/Rotate` de [page], qui doit être un entier écrit sur la page même. */
    private fun writtenRotation(page: COSDictionary): Int = (page.getItem(COSName.ROTATE) as COSInteger).intValue()

    private companion object {
        const val PAGES = 3
        const val QUARTER = 90
        const val ROTATE_BYTES = 32L
    }
}
