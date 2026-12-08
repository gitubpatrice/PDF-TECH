package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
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
}
