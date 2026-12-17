package com.pdftech.pdf_tech.engine.client

/**
 * Pourquoi le client arrête `:pdf` (D-062, A2) : une valeur, que chaque usager du processus reçoit avec sa mort
 * ([EngineConnection.whenStopped]). La première demandée l'emporte ; une mort que le client n'a pas demandée n'en a
 * pas.
 */
internal sealed interface StopCause {
    /** Une tâche annulée n'a pas rendu la main dans le délai de grâce (§3, R-10). */
    data object Watchdog : StopCause

    /** Le tas de `:pdf` est épuisé : son état n'est plus sûr (§3 ; D-060, point 2). */
    data object Exhausted : StopCause

    /**
     * Sous Android 8, un refus a perdu PdfRenderer pour `:pdf` (D-062, B6) : seul un processus neuf rend des pages. Ni
     * un plantage, ni la faute d'un document ouvert.
     */
    data object RendererSpoiled : StopCause
}
