package com.pdftech.pdf_tech.engine.client

import java.io.File
import java.io.IOException

/**
 * La marque des passages d'une session dans le natif de PdfRenderer (D-062, A3 ; B.3), dans son espace de travail
 * ([directory]) : `:pdf` y écrit le numéro de la page avant d'y entrer (0 pour l'ouverture et sa première page), et
 * l'efface au retour ([around]). Sous le verrou de rendu, un seul passage a lieu à la fois : une marque restée à la mort
 * de `:pdf` nomme la page sur laquelle il est mort, et la session qui la rendait ([blamedFor]).
 *
 * Pas de `fsync` (A3) : la marque doit survivre à `:pdf`, pas au système, et le noyau la garde dans son cache.
 */
internal class RenderMark(directory: File) {
    private val file = File(directory, NAME)

    /**
     * [block], un passage dans le natif pour la page [page], sous sa marque. Une marque qui ne s'écrit pas (le disque
     * plein) ne l'empêche pas : la mort qui suivrait ne serait imputée à personne.
     */
    fun <T> around(page: Int, block: () -> T): T {
        try {
            file.writeText(page.toString())
        } catch (expected: IOException) {
            // Voir plus haut : sans marque, le passage a lieu quand même.
        }
        try {
            return block()
        } finally {
            file.delete()
        }
    }

    /**
     * La page que la mort de `:pdf`, arrêté pour [cause], impute à cette session : celle de sa marque, si personne n'a
     * demandé l'arrêt ([cause] nulle) ; nulle sinon, ou sans marque. Un arrêt demandé a sa propre raison, que la
     * marque d'un passage en cours ne change pas.
     */
    fun blamedFor(cause: StopCause?): Int? = if (cause == null) read() else null

    private fun read(): Int? = try {
        file.readText().toIntOrNull()
    } catch (expected: IOException) {
        null
    }

    companion object {
        /** La page de la marque de l'ouverture : PdfRenderer y lit aussi la taille de la première page. */
        const val OPENING = 0

        private const val NAME = "rendering"
    }
}
