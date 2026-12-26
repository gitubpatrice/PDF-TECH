package com.pdftech.pdf_tech.engine.measure

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.PageTree
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.overlay.Overlay
import com.pdftech.pdf_tech.engine.overlay.OverlayBuilder
import com.pdftech.pdf_tech.engine.service.AnalysedDocument
import com.pdftech.pdf_tech.engine.service.CorpusPart
import com.pdftech.pdf_tech.engine.service.FileStamp
import com.pdftech.pdf_tech.engine.service.ProofExport
import com.pdftech.pdf_tech.engine.service.SessionInput
import com.pdftech.pdf_tech.engine.service.SessionStep
import com.pdftech.pdf_tech.engine.service.TextWork
import com.pdftech.pdf_tech.engine.write.BoundedOutput
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.FullWriter
import com.pdftech.pdf_tech.engine.write.ViewCopy
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.WrittenSize
import com.tom_roush.pdfbox.cos.COSDictionary
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Les mesures de D (D-062, D.4.2), sur demande (`-e mesures 1`), dans l'APK non debuggable, dans le processus du test : le
 * plafond de caractères d'une page, le délai du calque, ses plafonds, et le besoin en tas des deux. Les fiches s'exportent
 * dans `partie-e/texte/` et `partie-e/calque/`. Le test n'affirme que ce sans quoi une mesure ne vaudrait rien ; D-062 décide.
 */
class PartDMeasuresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "mesures-d")

    @Before
    fun onlyWhenAskedAndNeverDebuggable() {
        Measures.assumeAsked()
        Measures.requireNotDebuggable()
        CorpusPart.REAL.assumeOnTheDevice()
        PdfBoxSetup.init(context)
        folder.deleteRecursively()
        folder.mkdirs()
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /** Une page au plafond, sous deux formes : sa durée, son plus long écart entre deux points, son besoin en tas. */
    @Test
    fun aPageOfTextAtEachCeiling() {
        val run = started("texte")
        val fiches = mutableListOf<JSONObject>()
        for (characters in CHARACTERS) {
            val forms = mapOf("dense" to PartDDocuments.densePage(characters), "pire" to PartDDocuments.stackedPage(characters))
            forms.forEach { (form, pdf) ->
                val file = pdf.write(File(folder, "$form-$characters.pdf"))
                val times = List(REPEATS) { analysed(file) { read(it, 0, characters) } }
                assertWithMessage("$form, $characters : lue en entier").that(times.map(Reading::isComplete)).doesNotContain(false)
                val idle = HeapNeed.inThisProcess { analysed(file) { } }
                val reading = HeapNeed.inThisProcess { analysed(file) { read(it, 0, characters) } }
                fiches += JSONObject().put("form", form).put("characters", characters)
                    .put("readings", JSONArray(times.map(Reading::json))).put("idle", idle.json()).put("reading", reading.json())
                ProofExport.write(File(run, "plafonds.json"), fiches)
            }
        }
    }

    /** Chaque page du corpus réel, lue une fois sous le plafond de production. */
    @Test
    fun eachRealPageOfText() {
        val run = started("texte")
        val fiches = realFiles().flatMap { name ->
            analysed(Corpus.file(name)) { document ->
                document.pages {}.indices.map { read(document, it, CHARACTERS.first()).json().put("document", name).put("page", it) }
            }
        }
        ProofExport.write(File(run, "pages-reelles.json"), fiches)
    }

    /** Le délai du calque de chaque page du document annoté, puis de chaque page annotée du corpus réel. */
    @Test
    fun theOverlayOfEachPage() {
        val run = started("calque")
        val book = PartDDocuments.annotatedBook(PAGES, ANNOTATIONS).write(File(folder, "livre.pdf"))
        val fiches = overlaysOf("livre", book)
        assertWithMessage("calques du livre").that(fiches).hasSize(PAGES)
        ProofExport.write(File(run, "livre.json"), fiches)
        ProofExport.write(File(run, "reel.json"), realFiles().flatMap { overlaysOf(it, Corpus.file(it)) })
    }

    /** L'ouverture et le dessin d'un calque au plafond de pixels, à chaque palier d'annotations, puis d'octets. */
    @Test
    fun anOverlayAtEachCeiling() {
        val run = started("calque")
        val many = listOf("lignes" to LINE_TIERS, "mots" to WORD_TIERS).flatMap { (kind, tiers) ->
            tiers.map { "$kind $it" to PartDDocuments.highlights(it, kind == "mots").write(File(folder, "$kind-$it.pdf")) }
        }
        val heavy = MIB_TIERS.map { "octets $it Mio" to PartDDocuments.heavyStamp(it * MIB, File(folder, "o-$it.pdf")) }
        val fiches = (many + heavy).map { (tier, file) ->
            val times = List(REPEATS) { overlaysOf(tier, file, AT_THE_CAP).single() }
            val idle = HeapNeed.inThisProcess { opened(file).use { } }
            val building = HeapNeed.inThisProcess { opened(file).use { written(it, slotsOf(it).single())?.close() } }
            JSONObject().put("tier", tier).put("times", JSONArray(times)).put("idle", idle.json()).put("building", building.json())
        }
        ProofExport.write(File(run, "plafonds.json"), fiches)
    }

    private fun started(suite: String): File = ProofExport.run(context, suite).also(Measures::describeDevice)

    private fun realFiles(): List<String> = Corpus.realFacts.filterValues { !it.damaged }.keys.sorted()

    private fun opened(file: File): OpenedDocument = TestOpenings.opened(file, folder)

    private fun slotsOf(opened: OpenedDocument): List<COSDictionary> =
        PageTree.of(opened.document.documentCatalog.cosObject) {}.slots

    /** [block] sur [file], analysé comme par une session. */
    private fun <T> analysed(file: File, block: (AnalysedDocument) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val readable = SessionInput.Readable(descriptor, FileStamp.of(descriptor))
            val workspace = Workspace(folder, DiskSpace.of(context), PdfMemory.MAIN_MEMORY_BYTES)
            AnalysedDocument(opened(file), readable, workspace).use(block)
        }

    /** La page [page] lue par le travail de production, ses morceaux compris, [characters] caractères au plus. */
    private fun read(document: AnalysedDocument, page: Int, characters: Int): Reading {
        val gaps = Gaps()
        val work = TextWork(page, characters)
        var step = work.next(document, gaps::point)
        while (step is SessionStep.Partial) {
            gaps.point()
            step = work.next(document, gaps::point)
        }
        gaps.point()
        PdfBoxCaches.clear()
        return Reading(gaps.total, gaps.longest, ((step as SessionStep.Ended).end as SessionTaskEnd.TextRead).isComplete)
    }

    /** Une lecture : sa durée, le plus long écart entre deux points d'annulation, et si elle est entière. */
    private class Reading(val nanos: Long, val gap: Long, val isComplete: Boolean) {
        fun json(): JSONObject = JSONObject().put("nanos", nanos).put("longest_gap_nanos", gap).put("complete", isComplete)
    }

    /** Le temps entre deux points d'annulation. */
    private class Gaps {
        private val start = SystemClock.elapsedRealtimeNanos()
        private var last = start
        var longest = 0L
            private set
        val total: Long get() = last - start

        fun point() {
            val now = SystemClock.elapsedRealtimeNanos()
            longest = maxOf(longest, now - last)
            last = now
        }
    }

    /**
     * Le calque de chaque page de [file] qui en a un, chaque temps mesuré : construit, mesuré, écrit dans une copie sans nom,
     * ouvert, dessiné par-dessus la page. [maxPixels] borne l'image, dans une colonne de la largeur de l'écran ou plus large.
     */
    private fun overlaysOf(label: String, file: File, frame: PageFrame = onScreen()): List<JSONObject> {
        val pages = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        return opened(file).use { document ->
            slotsOf(document).mapIndexedNotNull { index, slot ->
                val clock = Clock()
                val overlay = written(document, slot, clock) ?: return@mapIndexedNotNull null
                val bytes = overlay.statSize
                val image = clock.timed("page") { drawn(pages, index, frame, onto = null) }
                val renderer = clock.timed("open") { PdfRenderer(overlay) }
                val shown = clock.timed("draw") { drawn(renderer, 0, frame, image) }
                renderer.close()
                clock.json().put("document", label).put("page", index).put("bytes", bytes)
                    .put("pixels", shown.width.toLong() * shown.height).also { shown.recycle() }
            }
        }.also { pages.close() }
    }

    /** Le calque de [page], écrit dans une copie sans nom, et sa lecture ; nul si la page n'en a pas. */
    private fun written(document: OpenedDocument, page: COSDictionary, clock: Clock = Clock()): ParcelFileDescriptor? {
        val withFields = Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
        val built = clock.timed("build") { OverlayBuilder(document.document, withFields, Int.MAX_VALUE).build(page) {} }
        if (built !is Overlay.Built) return null
        return built.document.use { overlay ->
            val bytes = clock.timed("size") { WrittenSize.ofFullSave(overlay.document, encrypts = false, checkpoint = {}).bytes }
            clock.timed("write") {
                val copy = ViewCopy.createIn(folder)
                val output = ParcelFileDescriptor.AutoCloseOutputStream(copy.writer)
                FullWriter.write(overlay, BoundedOutput.buffered(output, bytes) {}) {}
                copy.reader
            }
        }
    }

    /** La page [page] de [renderer] dans le cadre [frame], sur une image neuve, ou par-dessus [onto]. */
    private fun drawn(renderer: PdfRenderer, page: Int, frame: PageFrame, onto: Bitmap?): Bitmap = renderer.openPage(page).use { opened ->
        val plan = checkNotNull(PageFit.render(PageSize(opened.width.toFloat(), opened.height.toFloat()), frame))
        val image = onto
            ?: Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
        val transform = Matrix().apply {
            setScale(plan.scale, plan.scale)
            postTranslate(plan.dx, plan.dy)
        }
        opened.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        image
    }

    /** La page dans une colonne de la largeur de l'écran. */
    private fun onScreen(): PageFrame {
        val screen = context.resources.displayMetrics
        return PageFrame(minOf(screen.widthPixels, screen.heightPixels), maxPixels = PageFit.MAX_PIXELS)
    }

    /** Les durées nommées d'un calque, en nanosecondes. */
    private class Clock {
        private val times = JSONObject()

        fun <T> timed(name: String, block: () -> T): T {
            val start = SystemClock.elapsedRealtimeNanos()
            return block().also { times.put(name, SystemClock.elapsedRealtimeNanos() - start) }
        }

        fun json(): JSONObject = times
    }

    private companion object {
        const val MIB = 1 shl 20
        const val REPEATS = 3
        const val PAGES = 300
        const val ANNOTATIONS = 30

        /** Les plafonds de caractères : celui de la production d'abord, puis ceux qui le remplaceraient. */
        val CHARACTERS = listOf(50_000, 25_000, 12_500)
        val LINE_TIERS = listOf(60, 250)
        val WORD_TIERS = listOf(250, 500, 1_000, 2_000)
        val MIB_TIERS = listOf(2, 4, 8)

        /** Une colonne assez large pour que toute page atteigne le plafond de pixels. */
        val AT_THE_CAP = PageFrame(1 shl 16, maxPixels = PageFit.MAX_PIXELS)
    }
}
