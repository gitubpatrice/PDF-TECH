package com.pdftech.pdf_tech.engine.write

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.document.Verdict
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Un flux plus long que son `/Length` (relecture de la décision 7, D-060), sous Android : sous la JVM, le journal de
 * PdfBox lève sur la longueur invalide, et l'ouverture refuserait le fichier pour cette raison. Le parseur, que la
 * longueur déclarée ne mène pas à `endstream`, lit jusqu'à lui, puis remet la longueur déclarée
 * (`COSParser.parseCOSStream`) ; `COSWriter` recopie tout ce qu'il a lu. Les bornes de [WrittenSize] comptent ce que
 * le flux contient : la réécriture complète, et la révision qui le récrit.
 */
class LongerThanDeclaredTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "longueur-courte")
    private val input = File(folder, "entree.pdf")

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        folder.deleteRecursively()
        File(folder, SCRATCH).mkdirs()
        IrregularFiles.longerThanDeclared(input)
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun pdfBoxKeepsTheDeclaredLengthOfAStreamThatHoldsMore() {
        opened().use { document ->
            assertThat(dataOf(document.document).length).isEqualTo(IrregularFiles.DECLARED_LENGTH)
        }
    }

    @Test
    fun aFullRewriteCountsAllTheStreamHolds() {
        opened().use { document ->
            val revision = Revision(emptyList(), addedBytes = 0)
            val counted = SavePlan.measure(document, SaveMode.FULL, input.length(), revision) {}.outputBytes
            val output = ByteArrayOutputStream()
            SavePlan.save(document, Verdict.Allowed(SaveMode.FULL, PlanTerms()), Edit(revision) {}, output, RecordedSaveScope())

            assertBounds(counted, written = output.size().toLong())
        }
    }

    @Test
    fun aRevisionThatRewritesTheStreamCountsAllItHolds() {
        opened().use { document ->
            val revision = Revision(listOf(dataOf(document.document)), MARK_BYTES)
            val counted = SavePlan.measure(document, SaveMode.INCREMENTAL, input.length(), revision) {}.revisionBytes
            val output = ByteArrayOutputStream()
            val edit = Edit(revision) { pdf -> dataOf(pdf).setItem(MARK, MARK) }
            SavePlan.save(document, Verdict.Allowed(SaveMode.INCREMENTAL, PlanTerms()), edit, output, RecordedSaveScope())

            assertBounds(counted, written = output.size() - input.length())
        }
    }

    /** L'écrit tient dans la borne, et contient le flux entier ; la borne ne dépasse pas trois fois l'écrit, plus 8 Kio. */
    private fun assertBounds(counted: Long, written: Long) {
        assertThat(written).isGreaterThan(IrregularFiles.HELD_BYTES.toLong())
        assertThat(written).isAtMost(counted)
        assertThat(counted).isAtMost(written * LOOSENESS + SLACK_BYTES)
    }

    private fun opened(): OpenedDocument {
        val memory = PdfMemory(File(folder, SCRATCH), Long.MAX_VALUE, TestLimits.NO_WORKING_CEILING)
        val opening = DocumentOpener.open(RandomAccessFile(input, "r").channel, null, memory) {}
        return (opening as Opening.Opened).document
    }

    private fun dataOf(document: PDDocument): COSStream =
        document.documentCatalog.cosObject.getDictionaryObject(IrregularFiles.DATA) as COSStream

    private companion object {
        const val SCRATCH = "scratch"

        /** Ce que `/Marque /Marque` ajoute au dictionnaire du flux, et sa marge. */
        const val MARK_BYTES = 32L
        const val LOOSENESS = 3
        const val SLACK_BYTES = 8L * 1024
        val MARK: COSName = COSName.getPDFName("Marque")
    }
}
