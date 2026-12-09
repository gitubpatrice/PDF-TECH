package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.OutputFile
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
 * Il y crée `scratch/`, le dossier d'appoint de PdfBox, qu'il vide au début et à la fin de chaque étape, quelle qu'en
 * soit l'issue, `input/`, où `check` copie l'entrée jugée, et `out/`, où il écrit ses sorties (D-057).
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
    private val input = File(directory, INPUT)
    private val outputs = File(directory, OUT)

    init {
        check(directory.isDirectory) { "espace de travail absent" }
        if (!scratch.isRealDirectory() && !scratch.mkdir()) throw IOException("dossier d'appoint impossible à créer")
        // Le début d'une étape : une mort de `:pdf` a pu laisser plein le `scratch/` de la précédente.
        clearScratch()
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

    /**
     * `input/`, le dossier de la copie de l'entrée (D-057), créé au besoin. Seul le moteur y écrit ; la copie part avec
     * l'espace (R-21).
     *
     * @throws IOException il ne se crée pas, ou c'est un lien.
     */
    fun inputDirectory(): File {
        if (!input.isRealDirectory() && !input.mkdir()) throw IOException("dossier de la copie impossible à créer")
        return input
    }

    /**
     * Vide `out/` : le début de `run`. Une sortie restée d'un essai précédent du même plan (mort de `:pdf`, annulation
     * arrivée après le renommage) ne fait donc pas échouer sa relance.
     */
    fun clearOutputs() {
        if (outputs.isRealDirectory()) outputs.listFiles()?.forEach(::deleteTree)
    }

    /**
     * La sortie [file], à écrire dans `out/` : en `.nom.part`, nommée seulement par [PendingOutput.commit].
     *
     * @throws IllegalStateException [file] est déjà écrite : dans un `out/` vidé au début de `run`, c'est une erreur
     *   de programmation.
     * @throws IOException `out/` ne se crée pas, ou c'est un lien.
     */
    fun newOutput(file: OutputFile): PendingOutput {
        if (!outputs.isRealDirectory() && !outputs.mkdir()) throw IOException("dossier des sorties impossible à créer")
        val target = File(outputs, file.name)
        check(!target.exists()) { "sortie déjà écrite" }
        return PendingOutput(File(outputs, ".${file.name}$PART"), target, file)
    }

    companion object {
        /** Le dossier d'appoint de PdfBox, dans l'espace. */
        const val SCRATCH = "scratch"

        /** Le dossier de la copie de l'entrée, dans l'espace (D-057). */
        const val INPUT = "input"

        /** Le dossier des sorties, dans l'espace : la porte les y lit (D-053, D-057). */
        const val OUT = "out"

        /** Le suffixe d'un fichier pas encore fini : une sortie, la copie de l'entrée. */
        const val PART = ".part"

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
