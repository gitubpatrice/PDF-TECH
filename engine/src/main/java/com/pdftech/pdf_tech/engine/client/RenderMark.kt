package com.pdftech.pdf_tech.engine.client

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Un passage dans le natif de PdfRenderer : la page qu'il rend, ou le calque de ses annotations ([isOverlay] ; D-062, D.4). */
internal data class Passage(val page: Int, val isOverlay: Boolean = false)

/**
 * La marque des passages d'une session dans le natif de PdfRenderer (D-062, A3 ; B.3), dans son espace de travail
 * ([directory]) : `:pdf` y écrit le [Passage] avant d'y entrer (la page 0 pour l'ouverture et sa première page), et
 * l'efface au retour ([around]). Sous le verrou de rendu, un seul passage a lieu à la fois : une marque restée à la mort
 * de `:pdf` nomme la page sur laquelle il est mort, et la session qui la rendait ([blamedFor]).
 *
 * Ce que la marque ne distingue pas : un arrêt par le système (le manque de mémoire de l'appareil) pendant un passage,
 * imputé à sa page, le prix accepté par A3. `:pdf` qui s'arrête de lui-même attend la fin du passage en cours.
 *
 * La marque garde sa place (D-062, C.1, point 5) : un fichier de [SIZE] octets, récrit en place, ni tronqué ni effacé,
 * dont la première marque, celle de l'ouverture, prend la place. Un disque plein après l'ouverture ne l'empêche plus de
 * s'écrire, et une page qui tue PdfRenderer reste imputée.
 *
 * Pas de `fsync` (A3) : la marque doit survivre à `:pdf`, pas au système, et le noyau la garde dans son cache. La lire
 * est l'ouverture d'un fichier de quelques octets, que le client fait sur le fil qui apprend la mort de `:pdf`, parfois
 * le fil principal.
 */
internal class RenderMark(directory: File) {
    private val file = File(directory, NAME)

    /**
     * [block], le passage [passage] dans le natif, sous sa marque, que le blanc remplace au retour. Une marque
     * qui ne s'écrit pas (le disque plein dès l'ouverture) ne l'empêche pas : la mort qui suivrait ne serait imputée à
     * personne.
     */
    fun <T> around(passage: Passage, block: () -> T): T {
        write("${if (passage.isOverlay) OVERLAY else ""}${passage.page}$END")
        try {
            return block()
        } finally {
            write("")
        }
    }

    /**
     * [mark] complétée de blancs jusqu'à [SIZE], en une écriture au début du fichier : toujours sur le blanc qu'a laissé
     * la précédente, si bien qu'une marque lue en partie a un blanc avant [END], ou pas de [END], et ne se lit pas.
     */
    private fun write(mark: String) {
        try {
            RandomAccessFile(file, "rw").use { it.write(mark.padEnd(SIZE, BLANK).toByteArray(Charsets.US_ASCII)) }
        } catch (expected: IOException) {
            // Voir plus haut : sans marque, le passage a lieu quand même.
        }
    }

    /**
     * Le passage que la mort de `:pdf`, arrêté pour [cause], impute à cette session : celui de sa marque, si personne n'a
     * demandé l'arrêt ([cause] nulle) ou si un rendu a passé son échéance ; nul sinon, ou sans marque entière. Les
     * autres arrêts ont leur raison ailleurs, que la marque d'un passage en cours ne change pas.
     */
    fun blamedFor(cause: StopCause?): Passage? = when (cause) {
        null, StopCause.RenderDeadline -> read()
        StopCause.Watchdog, StopCause.Exhausted, StopCause.RendererSpoiled -> null
    }

    private fun read(): Passage? = try {
        val mark = file.readText().trimEnd(BLANK).takeIf { it.endsWith(END) }?.removeSuffix(END)
        mark?.removePrefix(OVERLAY)?.toIntOrNull()?.let { Passage(it, isOverlay = mark.startsWith(OVERLAY)) }
    } catch (expected: IOException) {
        null
    }

    companion object {
        /** Le passage de l'ouverture : PdfRenderer y lit aussi la taille de la première page. */
        val OPENING = Passage(page = 0)

        /** La taille du fichier de la marque : [OVERLAY], le plus long numéro de page (dix chiffres), [END], de la marge. */
        const val SIZE = 16

        /** Ce qui complète une marque, et le fichier quand aucun passage n'a lieu. */
        const val BLANK = ' '

        private const val NAME = "rendering"
        private const val END = "\n"

        /** Ce qui précède la page du passage de son calque. */
        private const val OVERLAY = "+"
    }
}
