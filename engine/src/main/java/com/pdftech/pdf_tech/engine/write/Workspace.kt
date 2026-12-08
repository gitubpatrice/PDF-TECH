package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.PdfMemory
import java.io.File
import java.io.IOException

/**
 * L'espace de travail d'une demande (R-17, docs/03-ARCHITECTURE.md §5 et §6) : un dossier de `cache/work/`, le seul
 * endroit où le moteur écrit. `check` et `run` d'un même plan partagent celui de leur demande. L'appli le crée avant
 * la demande et le supprime après (R-21) ; le moteur y crée `scratch/`, le dossier d'appoint de PdfBox, qu'il vide à la
 * fin de chaque étape, quelle qu'en soit l'issue.
 */
internal class Workspace private constructor(
    /** Le dossier de l'espace : l'appli y dépose les gros paramètres d'une demande (§3). */
    val directory: File,
) {
    private val scratch = File(directory, SCRATCH)

    /** La mémoire de travail de PdfBox pour un document de cette étape, qui déborde dans `scratch/`. */
    val memory: PdfMemory = PdfMemory(scratch)

    /** Vide `scratch/` : la fin d'une étape. Ce qui ne s'efface pas, l'appli l'efface avec l'espace (R-21). */
    fun clearScratch() {
        scratch.listFiles()?.forEach { it.deleteRecursively() }
    }

    companion object {
        private const val SCRATCH = "scratch"

        /** Le dossier des espaces de travail, dans le cache de l'appli, que partagent ses processus (§6). */
        fun root(cacheDir: File): File = File(cacheDir, "work")

        /**
         * L'espace [ref] sous [root], avec son `scratch/`. Absent, c'est une erreur de programmation : l'appli le crée
         * avant la demande.
         *
         * @throws IOException `scratch/` ne se crée pas.
         */
        fun resolve(root: File, ref: WorkspaceRef): Workspace {
            val directory = File(root, ref.name)
            check(directory.isDirectory) { "espace de travail absent" }
            val scratch = File(directory, SCRATCH)
            if (!scratch.isDirectory && !scratch.mkdir()) throw IOException("dossier d'appoint impossible à créer")
            return Workspace(directory)
        }
    }
}
