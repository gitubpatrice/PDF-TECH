package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Limit
import com.pdftech.pdf_tech.engine.document.PdfMemory
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * L'espace de travail d'une demande (R-17, docs/03-ARCHITECTURE.md §5 et §6) : un dossier de `work/`
 * ([WorkspaceRef.rootIn]), le seul endroit où le moteur écrit. `check` et `run` d'un même plan partagent celui de leur
 * demande. L'appli le crée avant la demande et le supprime après (R-21) : absent, c'est une erreur de programmation, et
 * le moteur ne le crée jamais.
 * Il y crée `scratch/`, le dossier d'appoint de PdfBox, qu'il vide au début et à la fin de chaque étape, quelle qu'en
 * soit l'issue, `input/`, où `check` copie l'entrée jugée, et `out/`, où il écrit ses sorties (D-057). Une session de
 * la visionneuse y laisse aussi la marque du passage dans PdfRenderer en cours quand `:pdf` s'est arrêté
 * ([com.pdftech.pdf_tech.engine.client.RenderMark]), et y crée sa copie réécrite, dans `view/`, sans nom ([viewCopy]).
 *
 * @throws IllegalStateException l'appli n'a pas créé l'espace.
 * @throws IOException `scratch/` ne se crée pas, ou c'est un lien : il n'est pas au moteur.
 */
internal class Workspace(
    /** Le dossier de l'espace : l'appli y dépose les gros paramètres d'une demande (§3). */
    val directory: File,
    private val space: DiskSpace,
    private val mainMemoryBytes: Long,
) {
    private val scratch = File(directory, SCRATCH)
    private val input = File(directory, INPUT)
    private val outputs = File(directory, OUT)
    private val view = File(directory, VIEW)

    init {
        check(directory.isDirectory) { "espace de travail absent" }
        if (!scratch.isRealDirectory() && !scratch.mkdir()) throw IOException("dossier d'appoint impossible à créer")
        // Le début d'une étape : une mort de `:pdf` a pu laisser plein le `scratch/` de la précédente.
        clearScratch()
    }

    /**
     * La mémoire de travail de PdfBox pour un document ouvert maintenant, au plus son plafond relatif [ceiling] (D-060,
     * décision 4), et qui déborde dans `scratch/` d'au plus la place allouable à cet instant (D-059) : à prendre la
     * copie faite, juste avant l'ouverture. Le débordement ne prend alors jamais plus que ce qu'Android permet, et la
     * place mesurée document ouvert ([missingBytes]) reste juste. Elle retient lequel des deux borne. Elle veut du
     * disque tout son plafond : s'il y est sûrement, le plafond borne, sans le compte d'Android ([QuickDiskSpace]).
     *
     * @throws IOException le disque ne se lit pas.
     */
    fun memory(ceiling: Limit): PdfMemory =
        PdfMemory(scratch, space.allocatableBytes(directory, wanted = ceiling.ceiling), ceiling, mainMemoryBytes)

    /**
     * Vide `scratch/` : la fin d'une étape. Un lien y est effacé, jamais ce qu'il désigne. Ce qui ne s'efface pas,
     * l'appli l'efface avec l'espace (R-21) : la fin d'une tâche ne lève pas.
     */
    fun clearScratch() {
        scratch.listFiles()?.forEach(::deleteTree)
    }

    /**
     * Les octets qui manquent pour écrire [bytes] octets de plus dans l'espace, zéro s'ils tiennent (R-20) : une mesure,
     * rien n'est libéré. Ce qu'occupent déjà la copie et le débordement de PdfBox est compté.
     *
     * @throws IOException le disque ne se lit pas.
     */
    fun missingBytes(bytes: Long): Long = (bytes - space.allocatableBytes(directory, wanted = bytes)).coerceAtLeast(0)

    /**
     * Rend libres [bytes] octets pour une écriture à venir dans l'espace ([DiskSpace.free]) : ce qui manque, zéro si
     * c'est fait.
     *
     * @throws com.pdftech.pdf_tech.engine.document.DiskFullException Android ne libère pas la place qu'il annonce
     *   (D-059) : l'utilisateur peut la libérer lui-même.
     * @throws IOException le disque ne se lit pas.
     */
    fun makeRoom(bytes: Long): Long = granted(bytes) { space.free(directory, bytes) }

    /**
     * Réserve [bytes] octets au fichier [file] de l'espace, dont c'est désormais la taille ([DiskSpace.reserve]) : ce
     * qui manque, zéro si c'est fait.
     *
     * @throws com.pdftech.pdf_tech.engine.document.DiskFullException Android ne donne pas la place qu'il annonce
     *   (D-059) : l'utilisateur peut la libérer lui-même.
     * @throws IOException le disque ne se lit pas, ou le fichier ne se réserve pas alors que la place y est.
     */
    fun reserve(file: FileDescriptor, bytes: Long): Long = granted(bytes) { space.reserve(file, bytes) }

    /**
     * [grant] si [bytes] octets tiennent ; ce qui manque sinon, ou si Android en a jugé autrement depuis la mesure.
     * Un refus alors que la place y est n'est pas un manque de place chiffré : son erreur sort, et dit ce qu'elle est.
     */
    private inline fun granted(bytes: Long, grant: () -> Unit): Long {
        val missing = missingBytes(bytes)
        if (missing > 0) return missing
        return try {
            grant()
            0
        } catch (refused: IOException) {
            missingBytes(bytes).takeIf { it > 0 } ?: throw refused
        }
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
     * Un document de plus pour PdfRenderer, sans nom ([ViewCopy] ; D-062, B.5.3, point 5, et D.4.3), dans `view/`, créé au
     * besoin et vidé de ce qu'un plantage y a laissé : une session à la fois par espace, sur un seul fil. Ceux d'avant,
     * déjà sans nom, y restent.
     *
     * @throws IOException `view/` ne se crée pas, ou c'est un lien ; la copie ne se crée pas sans nom.
     */
    fun viewCopy(): ViewCopy {
        if (!view.isRealDirectory() && !view.mkdir()) throw IOException("dossier de la copie à montrer impossible à créer")
        view.listFiles()?.forEach(::deleteTree)
        return ViewCopy.createIn(view)
    }

    /**
     * Vide `out/` : le début de `run`. Une sortie restée d'un essai précédent du même plan (mort de `:pdf`, annulation
     * arrivée après le renommage) ne fait donc pas échouer sa relance.
     */
    fun clearOutputs() {
        if (outputs.isRealDirectory()) outputs.listFiles()?.forEach(::deleteTree)
    }

    /**
     * La sortie [file], à écrire dans `out/` : en `.nom.part`, nommée seulement par [PendingOutput.commit], qui ne
     * dépasse pas [limitBytes] octets, la place faite pour elle (D-059), et qui appelle [checkpoint] avant chaque
     * écriture (§3).
     *
     * @throws IllegalStateException [file] est déjà écrite : dans un `out/` vidé au début de `run`, c'est une erreur
     *   de programmation.
     * @throws IOException `out/` ne se crée pas, ou c'est un lien.
     */
    fun newOutput(file: OutputFile, limitBytes: Long, checkpoint: () -> Unit): PendingOutput {
        if (!outputs.isRealDirectory() && !outputs.mkdir()) throw IOException("dossier des sorties impossible à créer")
        val target = File(outputs, file.name)
        check(!target.exists()) { "sortie déjà écrite" }
        return PendingOutput(File(outputs, ".${file.name}$PART"), target, file, limitBytes, checkpoint)
    }

    companion object {
        /** Le dossier d'appoint de PdfBox, dans l'espace. */
        const val SCRATCH = "scratch"

        /** Le dossier de la copie de l'entrée, dans l'espace (D-057). */
        const val INPUT = "input"

        /** Le dossier des sorties, dans l'espace ([WorkspaceRef.outputIn]). */
        const val OUT = WorkspaceRef.OUT

        /** Le dossier de la copie réécrite d'une session, le temps de la créer sans nom (D-062, B.5.3). */
        const val VIEW = "view"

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
 * Les espaces de travail des demandes : sous [root], où l'appli les crée, sur un disque dont [space] dit la place, avec,
 * pour chaque document ouvert, [mainMemoryBytes] en mémoire avant de déborder dans `scratch/` (R-14).
 */
internal class Workspaces(
    private val root: File,
    private val space: DiskSpace,
    private val mainMemoryBytes: Long = PdfMemory.MAIN_MEMORY_BYTES,
) {
    /** L'espace [ref] : voir [Workspace] pour ce qui le refuse. */
    fun resolve(ref: WorkspaceRef): Workspace = Workspace(File(root, ref.name), space, mainMemoryBytes)

    /** Les mêmes espaces pour les sessions, leur document ouvert sous [PdfMemory.SESSION_MAIN_MEMORY_BYTES] au plus (C.3.6). */
    fun forSessions() = Workspaces(root, space, minOf(mainMemoryBytes, PdfMemory.SESSION_MAIN_MEMORY_BYTES))
}
