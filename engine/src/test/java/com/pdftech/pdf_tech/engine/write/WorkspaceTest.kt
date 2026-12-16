package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.TestLimits
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.file.Files

/** L'espace de travail d'une demande (R-17, R-21) : l'appli le crée, le moteur y tient son `scratch/`. */
class WorkspaceTest {
    /** Ce qu'est `noBackupFilesDir` sous Android. */
    @TempDir
    lateinit var files: File

    private val root by lazy { File(files, "work") }
    private val ref = WorkspaceRef("demande")
    private val disk = FakeDisk()
    private val workspaces by lazy { Workspaces(root, disk) }
    private val directory by lazy { File(root, ref.name) }
    private val scratch by lazy { File(directory, Workspace.SCRATCH) }
    private val outputs by lazy { File(directory, Workspace.OUT) }

    /** Un dossier hors de l'espace, et un fichier à garder. */
    private val outside by lazy { File(files, "dehors").apply { mkdirs() } }
    private val kept by lazy { File(outside, "precieux").apply { writeText("à garder") } }

    @Test
    fun `the engine never creates a workspace the app did not`() {
        assertThrows<IllegalStateException> { workspaces.resolve(ref) }

        assertThat(directory.exists()).isFalse()
    }

    @Test
    fun `a workspace gets its scratch, which the end of a stage empties`() {
        directory.mkdirs()
        File(directory, "parametres").writeText("gros paramètres")

        val workspace = workspaces.resolve(ref)
        File(scratch, "sous-dossier").mkdirs()
        File(scratch, "sous-dossier/reste").writeText("débordement")
        File(scratch, "autre").writeText("débordement")

        assertThat(workspace.directory).isEqualTo(directory)
        workspace.clearScratch()

        assertThat(scratch.list()).isEmpty()
        assertThat(directory.list()).asList().containsExactly("parametres", Workspace.SCRATCH)
    }

    @Test
    fun `emptying scratch deletes a link, never what it points to`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        Files.createSymbolicLink(File(scratch, "lien").toPath(), outside.toPath())
        assertThat(kept.exists()).isTrue()

        workspace.clearScratch()

        assertThat(scratch.list()).isEmpty()
        assertThat(kept.readText()).isEqualTo("à garder")
    }

    @Test
    fun `a scratch that is a link is not the engine's`() {
        directory.mkdirs()
        Files.createSymbolicLink(scratch.toPath(), outside.toPath())
        assertThat(kept.exists()).isTrue()

        assertThrows<IOException> { workspaces.resolve(ref) }
    }

    @Test
    fun `a stage starts with an empty scratch, whatever the one before left`() {
        File(scratch, "sous-dossier").mkdirs()
        File(scratch, "sous-dossier/reste").writeText("débordement d'un :pdf mort")

        workspaces.resolve(ref)

        assertThat(scratch.list()).isEmpty()
    }

    @Test
    fun `an output is named only once committed`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        val committed = workspace.newOutput(OUTPUT, LIMIT, RUNNING).use { pending ->
            pending.stream.write(CONTENT)
            assertThat(outputs.list()).asList().containsExactly(".${OUTPUT.name}${Workspace.PART}")
            pending.commit()
        }

        assertThat(committed).isEqualTo(OUTPUT)
        assertThat(outputs.list()).asList().containsExactly(OUTPUT.name)
        assertThat(File(outputs, OUTPUT.name).readBytes()).isEqualTo(CONTENT)
    }

    @Test
    fun `an output closed without commit leaves nothing`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        workspace.newOutput(OUTPUT, LIMIT, RUNNING).use { pending -> pending.stream.write(CONTENT) }

        assertThat(outputs.list()).isEmpty()
    }

    /**
     * Une sortie ne dépasse pas ce que la tâche a compté pour elle (R-20, D-059) : au-delà, c'est une erreur de
     * compte, refusée dès l'écriture qui le fait, et qui ne laisse rien.
     */
    @Test
    fun `an output that outgrows its count is an error and leaves nothing`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        workspace.newOutput(OUTPUT, CONTENT.size - 1L, RUNNING).use { pending ->
            assertThrows<OutputOverrunException> { pending.stream.write(CONTENT) }
        }

        assertThat(outputs.list()).isEmpty()
    }

    @Test
    fun `an output of exactly its count is committed`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        workspace.newOutput(OUTPUT, CONTENT.size.toLong(), RUNNING).use { pending ->
            pending.stream.write(CONTENT)
            pending.commit()
        }

        assertThat(File(outputs, OUTPUT.name).readBytes()).isEqualTo(CONTENT)
    }

    /**
     * La sortie s'annule avant chaque écriture (§3, D-061) : une réécriture complète n'a plus rien à lire de l'entrée,
     * et ne s'annulerait pas sans elle. L'annulation passe avant le compte : une écriture qui dépasserait la place de
     * la sortie lève l'annulation, sans rien écrire ; puis la sortie ne laisse rien.
     */
    @Test
    fun `an output checks for cancellation before each write and its count`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        var checks = 0

        workspace.newOutput(OUTPUT, CONTENT.size.toLong()) { if (++checks > 1) throw Cancelled() }.use { pending ->
            pending.stream.write(CONTENT)
            assertThrows<Cancelled> { pending.stream.write(CONTENT) }
            assertThrows<Cancelled> { pending.stream.write(1) }
        }

        assertThat(checks).isEqualTo(3)
        assertThat(outputs.list()).isEmpty()
    }

    @Test
    fun `a part left by an earlier attempt is overwritten, not extended`() {
        outputs.mkdirs()
        File(outputs, ".${OUTPUT.name}${Workspace.PART}").writeText("le début d'une sortie bien plus longue")
        val workspace = workspaces.resolve(ref)

        workspace.newOutput(OUTPUT, LIMIT, RUNNING).use { pending ->
            pending.stream.write(CONTENT)
            pending.commit()
        }

        assertThat(File(outputs, OUTPUT.name).readBytes()).isEqualTo(CONTENT)
    }

    @Test
    fun `a name already written is a programming error, until the start of a run empties the outputs`() {
        File(outputs, "dossier").mkdirs()
        File(outputs, OUTPUT.name).writeText("sortie d'un essai précédent")
        val workspace = workspaces.resolve(ref)

        assertThrows<IllegalStateException> { workspace.newOutput(OUTPUT, LIMIT, RUNNING) }
        workspace.clearOutputs()

        assertThat(outputs.list()).isEmpty()
        workspace.newOutput(OUTPUT, LIMIT, RUNNING).use { it.commit() }
        assertThat(outputs.list()).asList().containsExactly(OUTPUT.name)
    }

    @Test
    fun `outputs that are a link are not the engine's`() {
        directory.mkdirs()
        Files.createSymbolicLink(outputs.toPath(), outside.toPath())
        assertThat(kept.exists()).isTrue()
        val workspace = workspaces.resolve(ref)

        assertThrows<IOException> { workspace.newOutput(OUTPUT, LIMIT, RUNNING) }
        workspace.clearOutputs()

        assertThat(outside.list()).asList().containsExactly(kept.name)
    }

    @Test
    fun `the folder of the input copy is created once, and never through a link`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        val input = workspace.inputDirectory()
        assertThat(input).isEqualTo(File(directory, Workspace.INPUT))
        assertThat(input.isDirectory).isTrue()
        assertThat(workspace.inputDirectory()).isEqualTo(input)

        input.delete()
        Files.createSymbolicLink(input.toPath(), outside.toPath())
        assertThat(kept.exists()).isTrue()

        assertThrows<IOException> { workspace.inputDirectory() }
    }

    /**
     * Ce qu'un document ouvert déborde dans `scratch/` est plafonné à la place que le disque peut accorder, mesurée à
     * chaque ouverture (D-059) : au-delà, c'est un disque plein, plus jamais un fichier qui le remplit.
     */
    @Test
    fun `the memory of an opened document overflows at most the room measured when it opens`() {
        directory.mkdirs()
        val workspace = Workspaces(root, disk, MAIN_MEMORY_BYTES).resolve(ref)

        disk.allocatable = 1_000
        val small = workspace.memory(TestLimits.NO_WORKING_CEILING)
        disk.allocatable = 5_000
        val larger = workspace.memory(TestLimits.NO_WORKING_CEILING)

        assertThat(small.setting.maxStorageBytes).isEqualTo(MAIN_MEMORY_BYTES + 1_000)
        assertThat(larger.setting.maxStorageBytes).isEqualTo(MAIN_MEMORY_BYTES + 5_000)
        assertThat(small.setting.tempDir).isEqualTo(scratch)
        assertThat(small.ceilingBinds).isFalse()
        assertThat(disk.granted).isEmpty()
    }

    /**
     * La mémoire d'un document ouvert est bornée par le plus petit de son plafond relatif et de la place, et retient
     * lequel borne ; à égalité, son plafond (D-060, décision 4). La mémoire principale est prise dans le plafond :
     * `MemoryUsageSetting` relèverait à elle un plafond plus petit.
     */
    @Test
    fun `the memory of an opened document is bounded by the smaller of its ceiling and the room`() {
        directory.mkdirs()
        val workspace = Workspaces(root, disk, MAIN_MEMORY_BYTES).resolve(ref)
        disk.allocatable = 1_000

        val roomBinds = workspace.memory(working(MAIN_MEMORY_BYTES + 1_001))
        val ceilingBinds = workspace.memory(working(MAIN_MEMORY_BYTES + 1_000))
        val belowMain = workspace.memory(working(MAIN_MEMORY_BYTES - 1))

        assertThat(roomBinds.ceilingBinds).isFalse()
        assertThat(roomBinds.setting.maxStorageBytes).isEqualTo(MAIN_MEMORY_BYTES + 1_000)
        assertThat(ceilingBinds.ceilingBinds).isTrue()
        assertThat(ceilingBinds.setting.maxStorageBytes).isEqualTo(MAIN_MEMORY_BYTES + 1_000)
        assertThat(belowMain.ceilingBinds).isTrue()
        assertThat(belowMain.setting.maxStorageBytes).isEqualTo(MAIN_MEMORY_BYTES - 1)
        assertThat(belowMain.setting.maxMainMemoryBytes).isEqualTo(MAIN_MEMORY_BYTES - 1)
    }

    /**
     * Ce que l'espace veut du disque (D-061, E3.5) : pour la mémoire d'un document ouvert, tout son plafond ; pour une
     * mesure, ce qu'elle mesure. Une place qui y est sûrement se dit alors sans le compte d'Android ([QuickDiskSpace]).
     */
    @Test
    fun `the workspace tells the disk how much it wants`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)

        workspace.memory(working(7_000))
        workspace.missingBytes(1_500)

        assertThat(disk.wanted).containsExactly(7_000L, 1_500L).inOrder()
    }

    private fun working(bytes: Long) = Limit(LimitKind.WORKING_BYTES, bytes)

    @Test
    fun `the room missing is measured, and nothing is freed by the measure`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        disk.allocatable = 1_000

        assertThat(workspace.missingBytes(1_500)).isEqualTo(500)
        assertThat(workspace.missingBytes(1_000)).isEqualTo(0)
        assertThat(workspace.missingBytes(10)).isEqualTo(0)
        assertThat(disk.granted).isEmpty()
    }

    @Test
    fun `room is asked of Android only when it is there, and only a reserve keeps it`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        disk.allocatable = 1_000

        assertThat(workspace.makeRoom(1_200)).isEqualTo(200)
        assertThat(workspace.reserve(FileDescriptor(), 1_200)).isEqualTo(200)
        assertThat(disk.granted).isEmpty()

        assertThat(workspace.makeRoom(800)).isEqualTo(0)
        assertThat(workspace.reserve(FileDescriptor(), 800)).isEqualTo(0)
        assertThat(disk.granted).containsExactly("free 800", "reserve 800").inOrder()
        assertThat(disk.allocatable).isEqualTo(200)
    }

    @Test
    fun `room taken by another between the measure and the grant is room missing`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        disk.allocatable = 1_000

        disk.takenBeforeGrant = 600
        assertThat(workspace.makeRoom(800)).isEqualTo(400)
        disk.takenBeforeGrant = 100
        assertThat(workspace.reserve(FileDescriptor(), 400)).isEqualTo(100)
        assertThat(disk.granted).isEmpty()
    }

    @Test
    fun `a grant refused while the room is there is an error, not room missing`() {
        directory.mkdirs()
        val workspace = workspaces.resolve(ref)
        disk.allocatable = 1_000
        val refused = IOException("fallocate refusé")
        disk.refusal = refused

        assertThat(assertThrows<IOException> { workspace.makeRoom(800) }).isSameInstanceAs(refused)
        assertThat(assertThrows<IOException> { workspace.reserve(FileDescriptor(), 800) }).isSameInstanceAs(refused)
    }

    /**
     * Un disque d'essai, qui fait d'une demande ce qu'Android en fait : il accorde ce qui tient, sinon il lève ; ou il
     * lève [refusal], quoi qu'il en soit. Une autre appli peut lui prendre [takenBeforeGrant] octets entre la mesure et
     * la demande.
     */
    private class FakeDisk : DiskSpace {
        var allocatable = Long.MAX_VALUE / 2
        var takenBeforeGrant = 0L
        var refusal: IOException? = null
        val granted = mutableListOf<String>()
        val wanted = mutableListOf<Long>()

        override fun allocatableBytes(directory: File, wanted: Long): Long = allocatable.also { this.wanted += wanted }

        override fun free(directory: File, bytes: Long) = grant("free", bytes, keeps = false)

        override fun reserve(file: FileDescriptor, bytes: Long) = grant("reserve", bytes, keeps = true)

        private fun grant(what: String, bytes: Long, keeps: Boolean) {
            allocatable -= takenBeforeGrant
            takenBeforeGrant = 0
            refusal?.let { throw it }
            if (bytes > allocatable) throw IOException("place insuffisante")
            if (keeps) allocatable -= bytes
            granted += "$what $bytes"
        }
    }

    /** L'annulation d'une tâche, telle que `write` la voit : ce que lève le point d'annulation qu'il reçoit. */
    private class Cancelled : RuntimeException()

    private companion object {
        val OUTPUT = OutputFile("sortie.pdf", OutputKind.PDF)
        val CONTENT = "%PDF-1.7 neuf".toByteArray()

        /** Le point d'annulation d'une tâche qui n'est pas annulée. */
        val RUNNING: () -> Unit = {}

        /** Une limite que les sorties de ces tests ne touchent pas. */
        const val LIMIT = 1_024L
        const val MAIN_MEMORY_BYTES = 4_096L
    }
}
