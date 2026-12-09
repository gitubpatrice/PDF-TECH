package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** L'espace de travail d'une demande (R-17, R-21) : l'appli le crée, le moteur y tient son `scratch/`. */
class WorkspaceTest {
    @TempDir
    lateinit var cache: File

    private val ref = WorkspaceRef("demande")
    private val workspaces by lazy { Workspaces(Workspaces.rootIn(cache)) }
    private val directory by lazy { File(Workspaces.rootIn(cache), ref.name) }
    private val scratch by lazy { File(directory, Workspace.SCRATCH) }
    private val outputs by lazy { File(directory, Workspace.OUT) }

    /** Un dossier hors de l'espace, et un fichier à garder. */
    private val outside by lazy { File(cache, "dehors").apply { mkdirs() } }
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

        val committed = workspace.newOutput(OUTPUT).use { pending ->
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

        workspace.newOutput(OUTPUT).use { pending -> pending.stream.write(CONTENT) }

        assertThat(outputs.list()).isEmpty()
    }

    @Test
    fun `a part left by an earlier attempt is overwritten, not extended`() {
        outputs.mkdirs()
        File(outputs, ".${OUTPUT.name}${Workspace.PART}").writeText("le début d'une sortie bien plus longue")
        val workspace = workspaces.resolve(ref)

        workspace.newOutput(OUTPUT).use { pending ->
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

        assertThrows<IllegalStateException> { workspace.newOutput(OUTPUT) }
        workspace.clearOutputs()

        assertThat(outputs.list()).isEmpty()
        workspace.newOutput(OUTPUT).use { it.commit() }
        assertThat(outputs.list()).asList().containsExactly(OUTPUT.name)
    }

    @Test
    fun `outputs that are a link are not the engine's`() {
        directory.mkdirs()
        Files.createSymbolicLink(outputs.toPath(), outside.toPath())
        assertThat(kept.exists()).isTrue()
        val workspace = workspaces.resolve(ref)

        assertThrows<IOException> { workspace.newOutput(OUTPUT) }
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

    private companion object {
        val OUTPUT = OutputFile("sortie.pdf", OutputKind.PDF)
        val CONTENT = "%PDF-1.7 neuf".toByteArray()
    }
}
