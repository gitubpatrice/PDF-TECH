package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.write.Workspace

/**
 * Ce qu'une étape reçoit du service qui l'exécute (docs/03-ARCHITECTURE.md §4) : le seul moyen de lire ses entrées, de
 * dire où elle en est, d'apprendre qu'on l'annule, et le seul endroit où écrire. Un outil sur un document n'en reçoit
 * que de quoi s'annuler et dire où il en est ([ModifyScope], D-057).
 */
internal interface JobScope {
    /**
     * L'espace de travail de la demande (R-17), résolu à la première lecture : une tâche qui n'ouvre aucun document n'y
     * touche pas. Son `scratch/` est vidé à la fin de l'étape.
     */
    val workspace: Workspace

    /**
     * Sort de l'étape par [JobCancelledException] si la tâche est annulée. Appelé aussi dans les flux de lecture et
     * d'écriture du moteur (§3), pour que les longs appels de bibliothèque s'annulent.
     */
    fun checkpoint()

    /** [done] unités sur [total] (R-09) : monotone, sur un total fixe ; le contraire est une erreur de programmation. */
    fun progress(done: Int, total: Int)

    /**
     * [input], que l'appli ouvre à cet instant, en lecture : l'étape ne fait que le lire, même si le fournisseur l'a
     * rendu en lecture et écriture (`client/InputOpener.kt`). L'étape le ferme après usage ; le service ferme à sa fin
     * ce qu'elle aurait laissé ouvert.
     *
     * Lève [InputUnavailableException] quand l'appli ne peut pas l'ouvrir.
     */
    fun openInput(input: InputRef): ParcelFileDescriptor
}

/**
 * La tâche est annulée. N'hérite pas d'`IOException`, que PdfBox rattrape ; si une bibliothèque l'avale quand même, le
 * drapeau reste levé, et le prochain [JobScope.checkpoint] la relance. Seul `service` la rattrape pour en faire un
 * résultat (R-22) ; le filet de l'ouverture des PDF l'avale avec les erreurs d'un fichier mal formé, et rappelle
 * [JobScope.checkpoint] pour la relancer (`document/DocumentOpener.kt`).
 */
internal class JobCancelledException : RuntimeException()

/** L'appli n'a pas pu ouvrir [input] ; `service` en fait l'échec `InputUnavailable`. */
internal class InputUnavailableException(val input: InputRef, val problem: InputProblem) : RuntimeException()
