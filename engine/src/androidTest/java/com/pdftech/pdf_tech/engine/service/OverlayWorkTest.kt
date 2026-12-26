package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.KnownOverlay
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfBoxSetup
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.document.TestOpenings
import com.pdftech.pdf_tech.engine.document.deflated
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.service.AnnotatedPages.withAppearance
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * La préparation du calque d'une page (D-062, D.4.3), dans ce processus : ce que la session en retient, ce qu'elle n'en
 * retient pas, et aucun fichier laissé ouvert, quelle qu'en soit l'issue.
 */
class OverlayWorkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.noBackupFilesDir, "calque-travail")
    private val overlays = PageOverlays(PdfRendererOpener)

    @Before
    fun setUp() {
        PdfBoxSetup.init(context)
        folder.deleteRecursively()
        folder.mkdirs()
        assertThat(descriptorsOnCopies()).isEqualTo(0)
    }

    @After
    fun tearDown() {
        overlays.close()
        folder.deleteRecursively()
        assertThat(descriptorsOnCopies()).isEqualTo(0)
    }

    /** Le calque prêt est donné au cache ; redemandé, il se dit prêt sans rien relire du document. */
    @Test
    fun aReadyOverlayIsMadeOnce() = analysed { document ->
        assertThat(made(document)).isEqualTo(READY)
        assertThat(descriptorsOnCopies()).isEqualTo(1)

        assertThat(made(document) { error("le document est relu") }).isEqualTo(READY)
        assertThat(descriptorsOnCopies()).isEqualTo(1)
    }

    /** Le disque plein se dit, et ne se retient pas : la place faite, la page a son calque. */
    @Test
    fun aFullDiskIsSaidAndNotRemembered() {
        val space = FillingSpace(DiskSpace.of(context))
        analysed(space = space) { document ->
            space.isFull = true
            assertThat(made(document)).isEqualTo(SessionTaskEnd.Failed(Failure.StorageFull))
            assertThat(descriptorsOnCopies()).isEqualTo(0)

            space.isFull = false
            assertThat(made(document)).isEqualTo(READY)
        }
    }

    @Test
    fun anOverlayOfTooManyBytesIsNotDrawable() = analysed { document ->
        assertThat(made(document, limits = OverlayLimits(annotations = 1, bytes = 100))).isEqualTo(NOT_DRAWABLE)

        // Retenu : un plafond plus haut n'y change rien.
        assertThat(made(document)).isEqualTo(NOT_DRAWABLE)
    }

    /**
     * Une apparence compressée, que lire demande plus que la mémoire de travail : la page n'aura pas de calque, et la suivante
     * se lit encore.
     */
    @Test
    fun anAppearanceBeyondTheWorkingMemoryIsNotDrawable() {
        val packed = deflated("0 0 m ".repeat(WORKING_BYTES / 2).toByteArray()).joinToString("") { "%02x".format(it) }
        val heavy = AnnotatedPages.annotated().withAppearance(packed, "/Filter [/ASCIIHexDecode /FlateDecode]")
        analysed(heavy.write(File(folder, "lourde.pdf")), memory(CEILING)) { document ->
            assertThat(made(document)).isEqualTo(NOT_DRAWABLE)
            assertThat(made(document, AnnotatedPages.BARE)).isEqualTo(NOTHING)
        }
    }

    /** Annulé pendant qu'il s'écrit, il ne laisse ni fichier ni souvenir. */
    @Test
    fun anOverlayCancelledWhileItIsWrittenLeavesNothing() = analysed { document ->
        assertThrows(JobCancelledException::class.java) {
            made(document) { if (descriptorsOnCopies() > 0) throw JobCancelledException() }
        }

        assertThat(descriptorsOnCopies()).isEqualTo(0)
        assertThat(overlays.known(0)).isNull()
    }

    /** Un champ de formulaire est au calque tant que PdfRenderer ne le dessine pas lui-même. */
    @Test
    fun aFieldIsLeftToPdfRendererWhenItDrawsFields() = analysed { document ->
        for ((drawsFields, expected) in mapOf(true to NOTHING, false to READY)) {
            PageOverlays(DrawingFields(drawsFields)).use { cache ->
                assertWithMessage("$drawsFields").that(made(document, AnnotatedPages.FIELD, overlays = cache)).isEqualTo(expected)
            }
        }
    }

    /** La fin du travail du calque de [page] de [document], en un pas. */
    private fun made(
        document: AnalysedDocument,
        page: Int = AnnotatedPages.SQUARE,
        limits: OverlayLimits = OverlayLimits(annotations = 10, bytes = 1L shl 20),
        overlays: PageOverlays = this.overlays,
        checkpoint: () -> Unit = {},
    ): SessionTaskEnd = (OverlayWork(page, limits, overlays).next(document, checkpoint) as SessionStep.Ended).end

    /** [test] sur [file], ouvert avec [memory], analysé comme par une session, dans un espace dont [space] dit la place. */
    private fun analysed(
        file: File = AnnotatedPages.write(File(folder, "annotee.pdf")),
        memory: PdfMemory = memory(TestLimits.NO_WORKING_CEILING),
        space: DiskSpace = DiskSpace.of(context),
        test: (AnalysedDocument) -> Unit,
    ) {
        val workspace = Workspace(File(folder, "espace").apply { mkdirs() }, space, PdfMemory.MAIN_MEMORY_BYTES)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val opened = (TestOpenings.opening(file, memory) as Opening.Opened).document
            AnalysedDocument(opened, SessionInput.Readable(descriptor, FileStamp.of(descriptor)), workspace).use(test)
        }
    }

    private fun memory(ceiling: Limit) = PdfMemory(TestOpenings.scratchIn(folder), TestOpenings.UNBOUNDED, ceiling)

    /** Le disque [disk], plein tant que [isFull]. */
    private class FillingSpace(private val disk: DiskSpace) : DiskSpace by disk {
        var isFull = false

        override fun allocatableBytes(directory: File, wanted: Long): Long =
            if (isFull) 0 else disk.allocatableBytes(directory, wanted)
    }

    private class DrawingFields(override val drawsFields: Boolean) : RasterOpener by PdfRendererOpener

    private companion object {
        const val WORKING_BYTES = 256 * 1024
        val CEILING = Limit(LimitKind.WORKING_BYTES, WORKING_BYTES.toLong())
        val READY = SessionTaskEnd.Overlaid(KnownOverlay.READY)
        val NOTHING = SessionTaskEnd.Overlaid(KnownOverlay.NOTHING)
        val NOT_DRAWABLE = SessionTaskEnd.Overlaid(KnownOverlay.NOT_DRAWABLE)
    }
}
