package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.PdfMemory
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * L'espace de travail d'une demande (R-17, docs/03-ARCHITECTURE.md §5 et §6) : un dossier de `cache/work/`, le seul
 * endroit où le moteur écrit. `check` et `run` d'un même plan partagent celui de leur demande. L'appli le crée avant
 * la demande et le supprime après (R-21) : absent, c'est une erreur de programmation, et le moteur ne le crée jamais.
 * Il y crée `scratch/`, le dossier d'appoint de PdfBox, qu'il vide à la fin de chaque étape, quelle qu'en soit l'issue.
 *
 * @throws IllegalStateException l'appli n'a pas créé l'espace.
 * @throws IOException `scratch/` ne se crée pas, ou c'est un lien : il n'est pas au moteur.
 */
internal class Workspace(
    /** Le dossier de l'espace : l'appli y dépose les gros paramètres d'une demande (§3). */
    val directory: File,
    mainMemoryBytes: Long,
) {
    private val scratch = File(directory, SCRATCH)

    init {
        check(directory.isDirectory) { "espace de travail absent" }
        if (!scratch.isRealDirectory() && !scratch.mkdir()) throw IOException("dossier d'appoint impossible à créer")
    }

    /** La mémoire de travail de PdfBox pour un document de cette étape, qui déborde dans `scratch/`. */
    val memory: PdfMemory = PdfMemory(scratch, mainMemoryBytes)

    /**
     * Vide `scratch/` : la fin d'une étape. Un lien y est effacé, jamais ce qu'il désigne. Ce qui ne s'efface pas,
     * l'appli l'efface avec l'espace (R-21) : la fin d'une tâche ne lève pas.
     */
    fun clearScratch() {
        scratch.listFiles()?.forEach(::deleteTree)
    }

    companion object {
        /** Le dossier d'appoint de PdfBox, dans l'espace. */
        const val SCRATCH = "scratch"

        /** Un dossier, et pas un lien vers un dossier. */
        private fun File.isRealDirectory() = Files.isDirectory(toPath(), LinkOption.NOFOLLOW_LINKS)

        /** Efface [file] et, si c'est un vrai dossier, ce qu'il contient ; sans suivre de lien. */
        private fun deleteTree(file: File) {
            if (file.isRealDirectory()) file.listFiles()?.forEach(::deleteTree)
            file.delete()
        }
    }
}

/**
 * Les espaces de travail des demandes : sous [root], où l'appli les crée, avec, pour chaque document ouvert,
 * [mainMemoryBytes] en mémoire avant de déborder dans `scratch/` (R-14).
 */
internal class Workspaces(private val root: File, private val mainMemoryBytes: Long = PdfMemory.MAIN_MEMORY_BYTES) {
    /** L'espace [ref] : voir [Workspace] pour ce qui le refuse. */
    fun resolve(ref: WorkspaceRef): Workspace = Workspace(File(root, ref.name), mainMemoryBytes)

    companion object {
        /** Le dossier des espaces de travail, dans le cache de l'appli, que partagent ses processus (§6). */
        fun rootIn(cacheDir: File): File = File(cacheDir, "work")
    }
}
