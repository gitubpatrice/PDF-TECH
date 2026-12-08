package com.pdftech.pdf_tech.engine.write

import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** L'espace de travail d'une demande (R-17, R-21) : l'appli le crée, le moteur y tient son `scratch/`. */
class WorkspaceTest {
    @TempDir
    lateinit var cache: File

    private val ref = WorkspaceRef("demande")
    private val root by lazy { Workspace.root(cache) }

    @Test
    fun `the engine never creates a workspace the app did not`() {
        assertThrows<IllegalStateException> { Workspace.resolve(root, ref) }

        assertThat(File(root, ref.name).exists()).isFalse()
    }

    @Test
    fun `a workspace gets its scratch, which the end of a stage empties`() {
        val directory = File(root, ref.name).apply { mkdirs() }
        File(directory, "parametres").writeText("gros paramètres")

        val workspace = Workspace.resolve(root, ref)
        val scratch = File(directory, "scratch")
        File(scratch, "sous-dossier").mkdirs()
        File(scratch, "sous-dossier/reste").writeText("débordement")
        File(scratch, "autre").writeText("débordement")

        assertThat(workspace.directory).isEqualTo(directory)
        workspace.clearScratch()

        assertThat(scratch.list()).isEmpty()
        assertThat(directory.list()).asList().containsExactly("parametres", "scratch")
    }
}
