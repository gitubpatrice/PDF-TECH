package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Ballast
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.pdftech.pdf_tech.engine.write.onEmulator
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * La copie de l'entrée, la place du disque (R-20, D-057) et les plafonds de l'outil (R-13, D-060, décision 3) : la
 * copie d'un plan plus récent prend la place de celle qu'elle remplace, sans quoi un document qui tient serait refusé
 * faute d'une place qu'il occupe déjà ; un plafond passe avant la place, et ne laisse rien dans `input/`. Le lest ne
 * tourne que sur un émulateur ([onEmulator]).
 */
class InputCopyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "copie-${UUID.randomUUID()}")
    private val ref = WorkspaceRef("demande")
    private val document = File(context.noBackupFilesDir, "grand-${UUID.randomUUID()}.pdf")

    @After
    fun tearDown() {
        root.deleteRecursively()
        document.delete()
    }

    @Test
    fun aNewCopyTakesTheRoomOfTheCopyItReplaces() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        document.writeBytes(Random(SEED).nextBytes(LARGE_BYTES))
        val workspace = workspace()
        assertThat(copied(workspace)).isTrue()

        Ballast(context).use { ballast ->
            // La copie précédente occupe LARGE_BYTES : la nouvelle ne tient que si elle en reprend la place.
            ballast.leave(LARGE_BYTES / 2L)

            assertThat(copied(workspace)).isTrue()
        }
    }

    /**
     * Un fichier plus grand que son plafond est refusé sur sa taille, avant d'être lu, et avant que sa place soit
     * réservée : rien n'est copié, et Android n'a rien alloué pour un fichier refusé de toute façon.
     */
    @Test
    fun aFileOverItsCeilingIsRefusedBeforeItIsCopied() {
        document.writeBytes(Random(SEED).nextBytes(SMALL_BYTES))
        val space = CountingSpace(androidSpace())
        val workspace = workspace(space)

        val copying = copyOf(document, workspace, tightened(inputBytes = SMALL_BYTES - 1L))

        assertThat(copying).isEqualTo(tooLarge(Refusal.TooLarge(LimitKind.INPUT_BYTES, SMALL_BYTES - 1L)))
        assertThat(inputOf(workspace)).isEmpty()
        assertThat(space.reservations).isEqualTo(0)
    }

    /** Un fichier de la taille même de son plafond passe : sa place est réservée, une fois. */
    @Test
    fun aFileAtItsCeilingIsCopied() {
        document.writeBytes(Random(SEED).nextBytes(SMALL_BYTES))
        val space = CountingSpace(androidSpace())

        assertThat(copyOf(document, workspace(space), tightened(inputBytes = SMALL_BYTES.toLong())))
            .isInstanceOf(Copying.Copied::class.java)
        assertThat(space.reservations).isEqualTo(1)
    }

    /**
     * Un tube sans fin (un fournisseur qui n'a pas de fichier à donner, et ne dit pas sa taille) est lu jusqu'à son
     * plafond, pas au-delà : refusé, il ne laisse rien dans `input/`. Le fournisseur n'a pu écrire, au plus, que le
     * plafond, un morceau de plus, et ce que tient le tube (64 Kio sous Linux).
     */
    @Test
    fun anEndlessPipeIsReadNoFurtherThanItsCeiling() {
        val workspace = workspace()
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        val written = AtomicLong()
        val feeder = endless(write, written)
        val counted = mutableListOf<Long>()
        val limits = tightened(inputBytes = SMALL_BYTES.toLong())

        val copying = read.use { InputCopy.copy(it, workspace, limits, { done, _ -> counted += done }) {} }

        assertThat(copying).isEqualTo(tooLarge(Refusal.TooLarge(LimitKind.INPUT_BYTES, SMALL_BYTES.toLong())))
        assertThat(inputOf(workspace)).isEmpty()
        // Sa taille n'étant pas dite, il ne compte rien : sa phase se donne à sa fin (D-060, décision 8).
        assertThat(counted).isEmpty()
        feeder.join(JOIN_MILLIS)
        assertThat(feeder.isAlive).isFalse()
        assertThat(written.get()).isAtMost(SMALL_BYTES + 2L * CHUNK_BYTES + PIPE_BYTES)
    }

    /**
     * La copie d'un fichier ordinaire compte ses octets sur sa taille, jusqu'au dernier ; la relecture de la copie, à
     * `run`, de même (D-060, décision 8).
     */
    @Test
    fun aCopyAndItsRereadingCountTheirBytesUpToTheLast() {
        document.writeBytes(Random(SEED).nextBytes(SMALL_BYTES))
        val workspace = workspace()
        val copied = mutableListOf<Pair<Long, Long>>()
        val reread = mutableListOf<Pair<Long, Long>>()

        val copying = copyOf(document, workspace, Limits.ROTATE) { done, total -> copied += done to total }
        val fingerprint = (copying as Copying.Copied).input.fingerprint
        InputCopy.reopen(workspace, fingerprint, { done, total -> reread += done to total }) {}?.channel?.close()

        for (counts in listOf(copied, reread)) {
            assertThat(counts.size).isGreaterThan(1)
            assertThat(counts.map { it.second }.toSet()).containsExactly(SMALL_BYTES.toLong())
            assertThat(counts.map { it.first }).isInStrictOrder()
            assertThat(counts.last().first).isEqualTo(SMALL_BYTES.toLong())
        }
    }

    /**
     * Un document qui ne tient pas, mais que sa structure fait refuser (trop d'objets) : refusé pour elle, pas faute de
     * place, que libérer ne servirait à rien. Elle se lit sur l'entrée même, et rien n'est copié.
     */
    @Test
    fun aDocumentThatDoesNotFitIsRefusedForItsStructureRatherThanForRoom() {
        assumeTrue("lest sur un émulateur seulement", onEmulator())
        largePdf(document)
        val workspace = workspace()

        Ballast(context).use { ballast ->
            ballast.leave(document.length() / 2)

            assertThat(copyOf(document, workspace, tightened(objects = 1)))
                .isEqualTo(tooLarge(Refusal.TooLarge(LimitKind.OBJECTS, 1)))
            assertThat(copyOf(document, workspace, Limits.ROTATE)).isInstanceOf(Copying.NoRoom::class.java)
            assertThat(inputOf(workspace)).isEmpty()
        }
    }

    private fun workspace(space: DiskSpace = androidSpace()): Workspace {
        File(root, ref.name).mkdirs()
        return Workspaces(root, space).resolve(ref)
    }

    private fun androidSpace() = AndroidDiskSpace(context.getSystemService(StorageManager::class.java))

    /** La place d'Android, qui compte les réservations qu'on lui demande. */
    private class CountingSpace(private val space: DiskSpace) : DiskSpace by space {
        private val reserved = AtomicInteger()
        val reservations: Int get() = reserved.get()

        override fun reserve(file: FileDescriptor, bytes: Long) {
            reserved.incrementAndGet()
            space.reserve(file, bytes)
        }
    }

    /** Vrai si [document] a été copié dans [workspace] ; faux s'il n'a pas eu la place. */
    private fun copied(workspace: Workspace): Boolean = when (val copying = copyOf(document, workspace, Limits.ROTATE)) {
        is Copying.Copied -> true
        is Copying.NoRoom -> false
        is Copying.TooLarge -> error("refusé par un plafond : $copying")
    }

    /** [InputCopy.copy] de [file], comptée par [meter], la copie refermée aussitôt faite. */
    private fun copyOf(file: File, workspace: Workspace, limits: ToolLimits, meter: Meter = Meter { _, _ -> }): Copying =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
            InputCopy.copy(source, workspace, limits, meter) {}.also { (it as? Copying.Copied)?.input?.channel?.close() }
        }

    private fun inputOf(workspace: Workspace): List<String> = workspace.inputDirectory().list().orEmpty().toList()

    private fun tooLarge(vararg reasons: Refusal.TooLarge) = Copying.TooLarge(reasons.toList())

    /**
     * Écrit dans [sink], sur un fil à part, des octets sans fin, jusqu'à ce que le lecteur parte ; puis le ferme. Il
     * compte dans [written] ce qu'il a écrit.
     */
    private fun endless(sink: ParcelFileDescriptor, written: AtomicLong) = thread {
        val chunk = Random(SEED).nextBytes(CHUNK_BYTES)
        try {
            while (true) written.addAndGet(Os.write(sink.fileDescriptor, chunk, 0, chunk.size).toLong())
        } catch (expected: ErrnoException) {
            // Plus de lecteur.
        } catch (expected: InterruptedIOException) {
            // Idem.
        } finally {
            try {
                sink.close()
            } catch (expected: IOException) {
                // Le lecteur est parti : rien à lui dire.
            }
        }
    }

    private companion object {
        const val LARGE_BYTES = 16 * 1024 * 1024
        const val SMALL_BYTES = 256 * 1024
        const val CHUNK_BYTES = 64 * 1024

        /** Ce que tient un tube Linux, par défaut. */
        const val PIPE_BYTES = 64 * 1024
        const val JOIN_MILLIS = 5_000L
        const val SEED = 20_261_210

        /** Les plafonds de Pivoter ([Limits.ROTATE]), sauf ceux que le test resserre. */
        fun tightened(inputBytes: Long = Limits.ROTATE.inputBytes.ceiling, objects: Long = Limits.ROTATE.objects.ceiling) =
            ToolLimits(
                inputBytes = inputBytes,
                encryptedInputBytes = minOf(inputBytes, Limits.ROTATE.encryptedInputBytes.ceiling),
                objects = objects,
                pages = Limits.ROTATE.pages.ceiling,
                revisionBytes = Limits.ROTATE.revisionBytes.ceiling,
                working = Limits.ROTATE.working,
            )

        /**
         * Un PDF sain de [LARGE_BYTES] octets environ, à table classique : le catalogue, ses pages, une page, et un
         * flux sans filtre qui fait le poids. Quatre objets.
         */
        fun largePdf(file: File) {
            val filler = "0".repeat(LARGE_BYTES)
            HandWrittenPdf()
                .put(1, "<< /Type /Catalog /Pages 2 0 R /Lest 4 0 R >>")
                .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
                .put(4, "<< /Length ${filler.length} >>\nstream\n$filler\nendstream")
                .write(file, HandWrittenPdf.Table.CLASSIC)
        }
    }
}
