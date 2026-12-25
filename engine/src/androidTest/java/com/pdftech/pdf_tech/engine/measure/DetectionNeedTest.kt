package com.pdftech.pdf_tech.engine.measure

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.StructureCheck
import com.pdftech.pdf_tech.engine.service.ProofExport
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Le besoin en tas de la détection d'une révision cachée au plafond des objets (D-062, C.3.5). Elle tourne sur le fil de
 * la session, avant PdfRenderer : son tas se prend sur la réserve des sessions, non sur celui des outils.
 *
 * Le pire document est une chaîne mixte (une table, et un flux de références) dont une seule section déclare tous les
 * objets : la détection garde alors la section, ses numéros triés et la fusion ensemble. Il s'écrit ici, et se lit dans un
 * fichier, comme celui d'une session. Le besoin se cherche par le lest ([HeapNeed]) dans le processus du test, dont le
 * tas propre se mesure de même, et se retranche.
 *
 * Sur demande (`-e mesures 1`) ; le résultat s'exporte dans `partie-e/detection/`.
 */
class DetectionNeedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theDetectionAtTheCeilingOfTheObjects() {
        Measures.assumeAsked()
        val file = File(context.noBackupFilesDir, "detection.pdf")
        try {
            file.outputStream().buffered().use { mixedChain(it, entries = (Limits.ROTATE.objects.ceiling - 1).toInt()) }
            assertThat(detected(file)).isEqualTo(HiddenRevision.NONE)

            val heapMiB = (Runtime.getRuntime().maxMemory() / MIB).toInt()
            val idle = needOf(heapMiB) {}
            val detecting = needOf(heapMiB) { detected(file) }

            val run = ProofExport.run(context, "detection").apply { mkdirs() }
            File(run, "resume.json").writeText(
                JSONObject().put("heap_mib", heapMiB).put("objects", Limits.ROTATE.objects.ceiling)
                    .put("idle", idle.json()).put("detecting", detecting.json()).toString(1),
            )
            assertThat(detecting).isInstanceOf(HeapNeed.Need.Measured::class.java)
        } finally {
            file.delete()
        }
    }

    /** Ce que la détection dit de [file], lu et borné comme par une session (`RenderSource`). */
    private fun detected(file: File): HiddenRevision = file.inputStream().channel.use { channel ->
        val bytes = ChannelBytes(channel, ChannelReads()) {}
        val chain = StructureCheck.chain(bytes)
        check(chain.sound && chain.sections.size == 2) { "chaîne mal écrite : elle ne se jugerait pas" }
        Limits.ROTATE.hiddenRevision(bytes, chain) {}
    }

    /** Le besoin de [work] dans ce processus, sur un tas de [heapMiB] Mio. */
    private fun needOf(heapMiB: Int, work: () -> Unit): HeapNeed.Need = HeapNeed.search(heapMiB) { ballastMiB ->
        try {
            val ballast = List(ballastMiB) { ByteArray(MIB) }
            work()
            // Relu après le travail : le lest reste tenu jusque-là.
            check(ballast.size == ballastMiB)
            HeapNeed.Trial.Passed
        } catch (expected: OutOfMemoryError) {
            HeapNeed.Trial.OutOfMemory
        }
    }

    /** Une table de [entries] objets en usage, dont le trailer nomme un flux de références d'une entrée (`/XRefStm`). */
    private fun mixedChain(output: OutputStream, entries: Int) {
        val header = "%PDF-1.5\n"
        val stream = "1 0 obj\n<</Type/XRef/Size 1/W[1 1 1]/Index[0 1]/Length 3>>stream\n$FREE_ENTRY\nendstream\nendobj\n"
        output.write((header + stream + "xref\n0 $entries\n").toByteArray(Charsets.US_ASCII))
        repeat(entries) { number ->
            output.write(String.format(Locale.ROOT, "%010d 00000 n \n", number + 1).toByteArray(Charsets.US_ASCII))
        }
        val table = header.length + stream.length
        output.write(
            "trailer\n<</Size $entries/Root 2 0 R/XRefStm ${header.length}>>\nstartxref\n$table\n%%EOF\n"
                .toByteArray(Charsets.US_ASCII),
        )
    }

    private companion object {
        const val MIB = 1 shl 20

        /** L'entrée du flux de références, de largeurs `[1 1 1]` : le type 0, libre, qui ne déclare rien. */
        const val FREE_ENTRY = "\u0000\u0000\u0000"
    }
}
