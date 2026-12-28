package com.pdftech.pdf_tech.startup

import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyLeftovers
import com.pdftech.pdf_tech.data.legacy.LegacyTakeover
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ce que la 1.x a laissé, repris au démarrage (D-065) : à côté d'[AppStartup], que rien ici ne retarde. En tâche de fond, et
 * chaque étape court quoi que donnent les autres, sauf l'effacement des restes, qui attend une reprise entière.
 */
@Singleton
class LegacyStartup @Inject constructor(
    private val takeover: LegacyTakeover,
    private val documents: LegacyDocuments,
    private val leftovers: LegacyLeftovers,
    @param:AppScope private val scope: CoroutineScope,
) {
    private val attempted = CompletableDeferred<Unit>()

    /** Attend la fin de la reprise des réglages, réussie ou non : l'écran s'ouvre alors dans son thème (D-065, E3). */
    suspend fun awaitTakeover() = attempted.await()

    /** Une fois par vie de l'appli, et dans le seul processus principal : [process] inconnu, rien ne bouge. */
    fun begin(process: AppProcess) {
        if (process != AppProcess.Main) {
            attempted.complete(Unit)
            return
        }
        scope.launch {
            startupStep("copies en clair de la 1.x") { leftovers.eraseExposed() }
            startupStep("mise à l'abri des copies de la 1.x") { takeover.shelterModifiedCopies() }
            val isDone = startupStep("reprise de la 1.x") { takeover.run() }
            attempted.complete(Unit)
            startupStep("documents de la 1.x") { documents.refresh() }
            if (isDone == true) startupStep("restes de la 1.x") { leftovers.eraseUseless() }
        }
    }
}
