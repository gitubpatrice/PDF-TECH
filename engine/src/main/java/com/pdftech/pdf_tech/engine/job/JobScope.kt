package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef

/**
 * Ce qu'un outil reçoit de la tâche qui l'exécute (docs/03-ARCHITECTURE.md §4) : le seul moyen de lire ses entrées, de
 * dire où il en est, et d'apprendre qu'on l'annule. L'espace de travail s'y ajoutera avec le premier outil qui écrit.
 */
internal interface JobScope {
    /**
     * Sort de l'outil par [JobCancelledException] si la tâche est annulée. Appelé aussi dans les flux de lecture et
     * d'écriture du moteur (§3), pour que les longs appels de bibliothèque s'annulent.
     */
    fun checkpoint()

    /** [done] unités sur [total] (R-09) : monotone, sur un total fixe ; le contraire est une erreur de programmation. */
    fun progress(done: Int, total: Int)

    /**
     * [input], que l'appli ouvre à cet instant, en lecture seule (vérifié : le reste est une erreur de programmation).
     * L'outil le ferme après usage ; la tâche ferme à sa fin ce qu'il aurait laissé ouvert.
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
