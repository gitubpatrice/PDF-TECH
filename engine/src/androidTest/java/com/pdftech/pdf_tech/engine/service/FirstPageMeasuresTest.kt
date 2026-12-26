package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.measure.Measures
import com.pdftech.pdf_tech.engine.write.BoundedOutput
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.FullWriter
import com.pdftech.pdf_tech.engine.write.Workspace
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * Le délai avant la première page (D-062, partie E, point 3) : de la demande d'ouverture à l'image reçue, comme l'appli
 * l'attend, l'analyse demandée comme par la visionneuse. Chaque document de [DOCUMENTS], [REPEATS] fois avec `:pdf` lié, puis
 * [REPEATS] fois juste après l'arrêt de `:pdf` : ce délai-là compte le démarrage du processus.
 *
 * Et l'écriture de la copie réécrite d'une session, le plus gros de son délai, avec son tampon et sans lui (D.4.3, point 7).
 *
 * Il tourne comme les mesures : sur demande (`-e mesures 1`), jamais dans un APK debuggable, et seulement avec le corpus réel
 * sur l'appareil. Ses fiches s'exportent dans `partie-e/premiere-page/` et `partie-e/copie-reecrite/`.
 */
internal class FirstPageMeasuresTest : SessionHarness(EngineService::class.java) {
    @Test
    fun theDelayBeforeTheFirstPage() {
        val run = measuring(FIRST_PAGE)
        // Le premier lancement de `:pdf`, et le code du client qui chauffe : hors de la mesure.
        firstPage(PLAIN, null)

        val fiches = DOCUMENTS.map { (name, password) ->
            val warm = process.acquire().use { List(REPEATS) { firstPage(name, password) } }
            val cold = List(REPEATS) {
                stopEngine()
                firstPage(name, password)
            }
            JSONObject().put("document", name).put("bytes", Corpus.file(name).length())
                .put("bound", JSONArray(warm.map(Delay::json))).put("started", JSONArray(cold.map(Delay::json)))
        }

        ProofExport.write(File(run, FICHES), fiches)
    }

    @Test
    fun theRewrittenCopyWithAndWithoutItsBuffer() {
        val run = measuring(REWRITTEN)
        PdfBoxSetup.init(context)

        val fiches = COPIED.map { name ->
            val passes = List(REPEATS) { written(name, isBuffered = true) to written(name, isBuffered = false) }
            assertWithMessage(name).that(passes.flatMap { it.toList() }.map(Written::bytes).distinct()).hasSize(1)
            JSONObject().put("document", name).put("bytes", passes.first().first.bytes)
                .put("buffered_nanos", JSONArray(passes.map { it.first.nanos }))
                .put("bare_nanos", JSONArray(passes.map { it.second.nanos }))
        }

        ProofExport.write(File(run, FICHES), fiches)
    }

    /** Le dossier de l'export [name], une fois sûr que la mesure vaut quelque chose. */
    private fun measuring(name: String): File {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        CorpusPart.REAL.assumeOnTheDevice()
        return ProofExport.run(context, name).also(Measures::describeDevice)
    }

    /** L'ouverture du document [name], puis l'image de sa première page, dans une colonne d'écran. */
    private fun firstPage(name: String, password: Password?): Delay {
        val file = Corpus.file(name)
        val workspace = newWorkspace()
        val start = SystemClock.elapsedRealtimeNanos()
        val opening = tracked(timeoutFor(file)) {
            sessions.open(InputRef(0), password, workspace, analysis = true, opener(file))
        }
        val opened = SystemClock.elapsedRealtimeNanos()
        val session = (opening as? Outcome.Done)?.value ?: error("$name : $opening")
        val rendering = runBlocking { session.render(0, SCREEN) }
        val shown = SystemClock.elapsedRealtimeNanos()
        (rendering as? Rendering.Rendered ?: error("$name : $rendering")).image.recycle()
        analysed(session)
        val settled = SystemClock.elapsedRealtimeNanos()
        session.close()
        ended(session)
        return Delay(opened - start, shown - opened, settled - start)
    }

    /** Le document [name] réécrit en entier dans une copie sans nom, comme `RewrittenCopy`, avec son tampon ou sans lui. */
    private fun written(name: String, isBuffered: Boolean): Written {
        val space = Workspace(directoryOf(newWorkspace()), DiskSpace.of(context), PdfMemory.MAIN_MEMORY_BYTES)
        return TestOpenings.opened(Corpus.file(name), space.directory).use { opened ->
            opened.document.isAllSecurityToBeRemoved = true
            val copy = space.viewCopy()
            copy.reader.use { reader ->
                val file = ParcelFileDescriptor.AutoCloseOutputStream(copy.writer)
                val output = if (isBuffered) BoundedOutput.buffered(file, Long.MAX_VALUE) {} else BoundedOutput(file, Long.MAX_VALUE) {}
                val start = SystemClock.elapsedRealtimeNanos()
                FullWriter.write(opened.document, output) {}
                Written(SystemClock.elapsedRealtimeNanos() - start, reader.statSize)
            }
        }
    }

    /** Ce qu'attend l'appli : l'ouverture, puis l'image ; et l'analyse finie, dès la demande. */
    private class Delay(val openingNanos: Long, val renderNanos: Long, val analysedNanos: Long) {
        fun json(): JSONObject = JSONObject().put("opening_nanos", openingNanos).put("render_nanos", renderNanos)
            .put("analysed_nanos", analysedNanos)
    }

    private class Written(val nanos: Long, val bytes: Long)

    private companion object {
        const val FIRST_PAGE = "premiere-page"
        const val REWRITTEN = "copie-reecrite"
        const val FICHES = "fiches.json"
        const val REPEATS = 5

        const val HEAVY = "reel/cartes-acrobat-63-mio.pdf"
        const val HEAVY_ENCRYPTED = "reel/iso-32000-chiffre-rc4.pdf"

        /** Un petit ; un chiffré, que la copie seule montre avant Android 15 ; un Word ; le plus gros chiffré ; le plus gros. */
        val DOCUMENTS = listOf(
            PLAIN to null,
            ENCRYPTED to passwordsOf(ENCRYPTED).first,
            "reel/word-365-hybride.pdf" to null,
            HEAVY_ENCRYPTED to null,
            HEAVY to null,
        )
        val COPIED = listOf("reel/word-365-hybride.pdf", HEAVY_ENCRYPTED, HEAVY)

        /** La colonne d'un téléphone. */
        val SCREEN = PageFrame(1_080, maxPixels = PageFit.MAX_PIXELS)
    }
}
