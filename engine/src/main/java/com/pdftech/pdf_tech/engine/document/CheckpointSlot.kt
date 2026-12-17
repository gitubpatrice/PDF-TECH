package com.pdftech.pdf_tech.engine.document

/**
 * Le point d'annulation d'un document qui sert à plusieurs opérations (D-062, conception de B.4, point 7 ; C2). Un
 * document de session s'ouvre une fois, puis sert à l'analyse, et en D à chaque tâche de session ; PdfBox garde le
 * point qu'on lui donne à l'ouverture. On lui donne donc [check], et chaque opération pose le sien le temps de son bloc
 * ([during]).
 *
 * Hors d'une opération, [check] lève : une lecture du document que personne n'a demandée est une erreur du moteur.
 * Tout se passe sur le fil de la session : un point est posé, lu et retiré par ce seul fil, sans verrou.
 */
internal class CheckpointSlot {
    private var current: (() -> Unit)? = null

    /** Le point de l'opération en cours ; une [IllegalStateException] s'il n'y en a pas. */
    fun check() {
        val checkpoint = current ?: error("une lecture du document hors d'une opération")
        checkpoint()
    }

    /** [block], sous [checkpoint] ; le point est retiré au retour, exception comprise. Une opération à la fois. */
    fun <T> during(checkpoint: () -> Unit, block: () -> T): T {
        if (current != null) error("une opération pendant une autre")
        current = checkpoint
        try {
            return block()
        } finally {
            current = null
        }
    }
}
