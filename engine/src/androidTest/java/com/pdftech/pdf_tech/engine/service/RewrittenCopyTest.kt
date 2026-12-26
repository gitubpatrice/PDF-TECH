package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DiskFullException
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.ExpectedEncryption
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.service.FrontierHarness.Companion.ENCRYPTED
import com.pdftech.pdf_tech.engine.service.RewrittenCopy.Made
import com.pdftech.pdf_tech.engine.service.SessionHarness.Companion.OWNER_ONLY
import com.pdftech.pdf_tech.engine.service.SessionHarness.Companion.WRONG_PASSWORD
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.OutputOverrunException
import com.pdftech.pdf_tech.engine.write.Workspace
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * La copie réécrite d'une session (D-062, B.5.3, point 4), faite dans ce processus, hors de toute session : ce qu'elle
 * écrit (chaque chiffré sain du corpus, en clair, sans nom, sous sa borne), ce qu'elle laisse (rien dans `scratch/`,
 * son seul lecteur à l'appelant), et la liste fermée de ses fins, chacune par ce qui la cause. Ce que la session en
 * fait (le secours, la précaution, le repli, la voie) est dans [SessionCopyTest].
 */
internal class RewrittenCopyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Hors du cache, comme les espaces de l'appli (D-058). */
    private val root = File(context.noBackupFilesDir, "rewritten-copy")
    private val directory = File(root, "espace")
    private val scratch = File(directory, Workspace.SCRATCH)
    private val view = File(directory, Workspace.VIEW)

    /** Le point d'annulation des copies. */
    private var checkpoint: () -> Unit = {}

    @Before
    fun freshSpace() {
        root.deleteRecursively()
        check(directory.mkdirs())
    }

    @After
    fun noSpaceLeft() {
        root.deleteRecursively()
    }

    /**
     * Chaque chiffré sain du corpus, ouvert par PdfBox avec un mot de passe qui l'ouvre, se copie : en clair, sans nom
     * dès sa création, son descripteur d'écriture fermé, sous sa borne (une écriture au-delà aurait fait échouer la
     * copie), `scratch/` vide après elle. Fermé, son lecteur ne laisse rien.
     */
    @Test
    fun everySoundEncryptedFileOfTheCorpusIsCopiedInClearWithoutAName() {
        for ((name, encryption) in Corpus.standardEncrypted) {
            val made = copyOf(Corpus.file(name), openingPassword(encryption))

            val reader = (made as? Made.Written)?.reader
            assertWithMessage(name).that(reader).isNotNull()
            reader!!.use {
                assertWithMessage(name).that(Os.readlink("/proc/self/fd/${it.fd}")).endsWith(" (deleted)")
                assertWithMessage(name).that(view.list()).isEmpty()
                assertWithMessage(name).that(scratch.list()).isEmpty()
                assertWithMessage(name).that(namesEncrypt(it)).isFalse()
                // Le lecteur seul : l'écriture est fermée.
                assertWithMessage(name).that(descriptorsOnCopies()).isEqualTo(1)
            }
            assertWithMessage(name).that(descriptorsOnCopies()).isEqualTo(0)
        }
    }

    /**
     * Ce que PdfBox laisse dans `scratch/` (le débordement de ses flux, en clair pour un chiffré) n'y reste pas après la
     * copie, écrite ou non (point 6).
     */
    @Test
    fun whatPdfBoxLeavesInScratchIsGoneAfterTheCopy() {
        val file = Corpus.file(OWNER_ONLY)

        val written = copyOf(file, pdfBox = leaving(PdfBoxOpener(DocumentOpener::open)))
        (written as Made.Written).reader.close()
        assertThat(scratch.list()).isEmpty()

        val refused = copyOf(file, pdfBox = leaving { channel, _, _, _ -> channel.use { Opening.Refused(Refusal.Unreadable) } })
        assertThat(refused).isInstanceOf(Made.NotMade::class.java)
        assertThat(scratch.list()).isEmpty()
    }

    /**
     * Chaque plafond refuse la copie pour lui seul, sans rien écrire : la taille d'un chiffré, ses pages, et ce qu'elle
     * écrirait ([ToolLimits.rewrittenBytes]), mesuré document ouvert, bien plus que trois fois l'entrée pour un fichier
     * dont les objets sont compressés ensemble ([swelling]).
     */
    @Test
    fun aCopyBeyondACeilingIsRefusedForItAlone() {
        val encrypted = tightened(encryptedInputBytes = 1)
        assertThat(endOf(copyOf(Corpus.file(OWNER_ONLY), limits = encrypted)))
            .isEqualTo(JobEnd.Refused(listOf(encrypted.encryptedInputBytes.exceeded)))

        val onePage = tightened(pages = 1)
        assertThat(endOf(copyOf(twoPages(), limits = onePage))).isEqualTo(JobEnd.Refused(listOf(onePage.pages.exceeded)))

        val file = swelling()
        val bytes = file.length()
        val swollen = tightened(inputBytes = bytes, encryptedInputBytes = bytes)
        assertThat(endOf(copyOf(file, limits = swollen))).isEqualTo(JobEnd.Refused(listOf(swollen.rewrittenBytes.exceeded)))

        assertThat(view.list().orEmpty()).isEmpty()
        assertThat(descriptorsOnCopies()).isEqualTo(0)
    }

    /**
     * La mesure s'arrête au plafond qu'elle dépasse. Deux copies refusées, donc sans écriture, qui lirait aussi le point
     * d'annulation : l'une juste sous ce que pèse la copie, sa mesure presque entière ; l'autre bien avant.
     */
    @Test
    fun theMeasureOfACopyStopsAtItsCeiling() {
        val file = swelling()
        val whole = (copyOf(file) as Made.Written).reader.use { it.statSize }

        val (late, early) = listOf(whole / 3 - 1, file.length()).map { bytes ->
            val limits = tightened(inputBytes = bytes, encryptedInputBytes = bytes)
            var calls = 0
            checkpoint = { calls++ }
            assertThat(endOf(copyOf(file, limits = limits))).isEqualTo(JobEnd.Refused(listOf(limits.rewrittenBytes.exceeded)))
            calls
        }

        assertThat(early).isLessThan(late - MEMBERS / 4)
    }

    /** La place qui manque avant d'écrire refuse la copie (`NotEnoughSpace`), sans rien créer. */
    @Test
    fun aCopyWithoutRoomIsRefusedBeforeAnythingIsWritten() {
        val end = endOf(copyOf(Corpus.file(OWNER_ONLY), space = NoRoom))

        val missing = ((end as JobEnd.Refused).reasons.single() as Refusal.NotEnoughSpace).missingBytes
        assertThat(missing).isGreaterThan(0)
        assertThat(view.list().orEmpty()).isEmpty()
    }

    /** PdfBox qui refuse le fichier refuse la copie pour la même raison. */
    @Test
    fun aCopyThatPdfBoxRefusesIsRefusedForItsReason() {
        assertThat(endOf(copyOf(Corpus.file(ENCRYPTED), Password(WRONG_PASSWORD))))
            .isEqualTo(JobEnd.Refused(listOf(Refusal.WrongPassword)))
    }

    /**
     * Une écriture au-delà de la borne échoue (`Internal`), et ne laisse aucun descripteur : le document grossit entre
     * la mesure et l'écriture ([Swelling]), comme si la mesure ne le bornait pas.
     */
    @Test
    fun aCopyThatOutgrowsItsBoundFailsAndLeavesNothing() {
        var opened: PDDocument? = null
        val pdfBox = PdfBoxOpener { channel, password, memory, checkpoint ->
            DocumentOpener.open(channel, password, memory, checkpoint).also { opened = (it as Opening.Opened).document.document }
        }

        val end = endOf(copyOf(Corpus.file(OWNER_ONLY), pdfBox = pdfBox, space = Swelling(DiskSpace.of(context)) { opened!! }))

        assertThat(end).isEqualTo(JobEnd.Failed(Failure.Internal))
        assertThat(descriptorsOnCopies()).isEqualTo(0)
        assertThat(view.list().orEmpty()).isEmpty()
    }

    /**
     * Les fins de la copie forment une liste fermée (point 4) : ses deux cas propres, ceux de `DocumentTask`, puis
     * celle de R-22 ; ce qui finit l'ouverture elle-même (l'annulation, le tas épuisé, le processus épuisé) repart tel
     * quel, jamais une fin de la copie. Chacune levée par PdfBox à l'ouverture.
     */
    @Test
    fun eachEndOfTheCopyIsInItsClosedList() {
        val working = Refusal.TooLarge(LimitKind.WORKING_BYTES, 1)
        val ends = listOf(
            TooLargeException(working, IOException()) to JobEnd.Refused(listOf(working)),
            InputReadException(IOException()) to JobEnd.Failed(Failure.InputUnavailable(INPUT, InputProblem.READ_FAILED)),
            DiskFullException(IOException()) to JobEnd.Failed(Failure.StorageFull),
            StackOverflowError() to JobEnd.Refused(listOf(Refusal.Unreadable)),
            OutputOverrunException(1) to JobEnd.Failed(Failure.Internal),
            IllegalStateException("une bibliothèque qui lève") to JobEnd.Failed(Failure.Internal),
        )
        for ((thrown, end) in ends) {
            assertWithMessage(thrown.javaClass.simpleName).that(endOf(copyOf(Corpus.file(OWNER_ONLY), pdfBox = throwing(thrown))))
                .isEqualTo(end)
        }

        for (thrown in listOf(JobCancelledException(), OutOfMemoryError("épreuve"), ExhaustedEngineException())) {
            val rethrown = runCatching { copyOf(Corpus.file(OWNER_ONLY), pdfBox = throwing(thrown)) }.exceptionOrNull()
            assertWithMessage(thrown.javaClass.simpleName).that(rethrown).isSameInstanceAs(thrown)
        }
        assertThat(scratch.list()).isEmpty()
    }

    /**
     * La copie de [file] ouvert avec [password], sous [limits] (ceux de Pivoter), par [pdfBox], sur un disque dont
     * [space] dit la place ; son point d'annulation ne lève jamais.
     */
    private fun copyOf(
        file: File,
        password: Password? = null,
        limits: ToolLimits = Limits.ROTATE,
        pdfBox: PdfBoxOpener = PdfBoxOpener(DocumentOpener::open),
        space: DiskSpace = DiskSpace.of(context),
    ): Made {
        val rules = SessionRules(PdfRendererOpener, SessionLimits(limits, limits, 0, OverlayLimits(0, 0)), pdfBox = pdfBox)
        val workspace = Workspace(directory, space, PdfMemory.MAIN_MEMORY_BYTES)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            RewrittenCopy(rules, workspace, INPUT, checkpoint).of(descriptor, password)
        }
    }

    /** La fin d'une copie qui ne s'est pas faite ; écrite, son lecteur fermé, la copie est l'erreur du test. */
    private fun endOf(made: Made): JobEnd = when (made) {
        is Made.NotMade -> made.end
        is Made.Written -> {
            made.reader.close()
            error("copie écrite")
        }
    }

    /** [opener], qui laisse d'abord un fichier dans le dossier de débordement, comme PdfBox ses flux. */
    private fun leaving(opener: PdfBoxOpener) = PdfBoxOpener { channel, password, memory, checkpoint ->
        memory.scratchDir.mkdirs()
        File(memory.scratchDir, LEFTOVER).writeText("un flux en clair")
        opener.open(channel, password, memory, checkpoint)
    }

    /** Une ouverture de PdfBox qui lève [thrown], le canal fermé. */
    private fun throwing(thrown: Throwable) = PdfBoxOpener { channel, _, _, _ -> channel.use { throw thrown } }

    /** Deux pages marquées, en clair. */
    private fun twoPages(): File = HandWrittenPdf()
        .put(1, "<< /Type /Catalog /Pages 2 0 R >>")
        .put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>")
        .put(3, PAGE)
        .put(4, PAGE)
        .write(File(root, "deux-pages.pdf"))

    /**
     * Un fichier en clair dont l'enregistrement complet pèse bien plus que trois fois ses octets : [MEMBERS] objets
     * semblables, que le catalogue désigne, compressés ensemble dans un flux d'objets, que PdfBox écrit un à un.
     */
    private fun swelling(): File {
        val members = (FIRST_MEMBER until FIRST_MEMBER + MEMBERS).associateWith { "<< /Note ($NOTE) >>" }
        val notes = members.keys.joinToString(" ", "[", "]") { "$it 0 R" }
        return HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R /Notes $NOTES 0 R >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, PAGE)
            .putStream(OBJECT_STREAM, mapOf(NOTES to notes) + members)
            .write(File(root, "gonfle.pdf"))
    }

    /** Un disque sans place. */
    private object NoRoom : DiskSpace {
        override fun allocatableBytes(directory: File, wanted: Long) = 0L

        override fun free(directory: File, bytes: Long) = Unit

        override fun reserve(file: FileDescriptor, bytes: Long) = Unit
    }

    /**
     * Le disque [disk], qui fait grossir le document [opened] quand la copie lui fait de la place, juste avant d'écrire :
     * ce qu'elle écrira dépasse alors ce qu'elle a mesuré.
     */
    private class Swelling(private val disk: DiskSpace, private val opened: () -> PDDocument) : DiskSpace by disk {
        override fun free(directory: File, bytes: Long) {
            disk.free(directory, bytes)
            opened().documentCatalog.cosObject.setString(GROWN, "x".repeat(GROWTH))
        }
    }

    private companion object {
        val INPUT = InputRef(0)
        const val LEFTOVER = "reste"
        const val PAGE = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>"
        const val NOTES = 5
        const val OBJECT_STREAM = 6
        const val FIRST_MEMBER = 7
        const val MEMBERS = 3_000
        const val NOTE = "une note que rien ne distingue de la suivante, et que la compression réduit presque à rien"
        const val GROWN = "Grossi"
        const val GROWTH = 64 * 1024
    }
}

/**
 * Un mot de passe qui ouvre le chiffré [encryption] par PdfBox : celui du propriétaire, ou, vide, celui de l'utilisateur
 * (la sonde ne compte le mot de passe vide que comme mot de passe utilisateur) ; nul si l'un et l'autre sont vides.
 */
internal fun openingPassword(encryption: ExpectedEncryption): Password? =
    listOf(encryption.owner, encryption.user).firstOrNull { !it.isNullOrEmpty() }?.let(::Password)

/** Les descripteurs de ce processus ouverts sur une copie réécrite, dans `view/` d'un espace. */
internal fun descriptorsOnCopies(): Int = OpenFiles.of().count { "/${Workspace.VIEW}/" in it }

/**
 * Le fichier de [file] porte le nom `/Encrypt` : lu par fenêtres, sans déplacer sa position (PdfRenderer le lira
 * ensuite), et sans le tenir entier dans le tas du test (le plus gros fichier du corpus réel fait 63 Mio).
 */
internal fun namesEncrypt(file: ParcelFileDescriptor): Boolean {
    val size = Os.fstat(file.fileDescriptor).st_size
    val window = ByteArray(WINDOW_BYTES)
    var start = 0L
    var found = false
    while (!found && start < size) {
        val count = Os.pread(file.fileDescriptor, window, 0, window.size, start)
        check(count > 0) { "lecture vide à $start sur $size octets" }
        found = String(window, 0, count, Charsets.ISO_8859_1).contains(ENCRYPT)
        // La fenêtre suivante reprend le nom qu'a pu couper celle-ci ; la dernière finit la lecture.
        start = if (start + count >= size) size else start + maxOf(1, count - ENCRYPT.length + 1)
    }
    return found
}

private const val ENCRYPT = "/Encrypt"
private const val WINDOW_BYTES = 1 shl 20
