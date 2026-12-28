package com.pdftech.pdf_tech.startup

import androidx.annotation.VisibleForTesting
import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyLeftovers
import com.pdftech.pdf_tech.data.legacy.LegacyTakeover
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Ce que la 1.x a laissé, repris au démarrage (D-065) : à côté d'[AppStartup], que rien ici ne retarde. En tâche de fond, et
 * chaque étape court quoi que donnent les autres, sauf l'effacement des restes, qui attend une reprise entière.
 */
@Singleton
class LegacyStartup internal constructor(
    private val takeover: LegacyTakeover,
    private val documents: LegacyDocuments,
    private val leftovers: LegacyLeftovers,
    private val scope: CoroutineScope,
    private val patience: Duration,
) {
    @Inject
    constructor(
        takeover: LegacyTakeover,
        documents: LegacyDocuments,
        leftovers: LegacyLeftovers,
        @AppScope scope: CoroutineScope,
    ) : this(takeover, documents, leftovers, scope, PATIENCE)

    private val attempted = CompletableDeferred<Unit>()

    /** Le travail de [begin], nul s'il n'y en a pas : l'appli qui porte les tests fait le sien dans leur bac à sable. */
    @VisibleForTesting
    internal var work: Job? = null
        private set

    /** Attend la reprise des réglages, réussie ou non : l'écran s'ouvre alors dans son thème (D-065, E3). */
    suspend fun awaitTakeover() = attempted.await()

    /** Une fois par vie de l'appli, et dans le seul processus principal : [process] inconnu, rien ne bouge. */
    fun begin(process: AppProcess) {
        if (process != AppProcess.Main) {
            attempted.complete(Unit)
            return
        }
        work = scope.launch {
            startupStep("copies en clair de la 1.x") { leftovers.eraseExposed() }
            startupStep("mise à l'abri des copies de la 1.x") { takeover.shelterModifiedCopies() }
            val attempt = async { startupStep("reprise de la 1.x") { takeover.run() } }
            val isInTime = withTimeoutOrNull(patience) { attempt.join() } != null
            attempted.complete(Unit)
            startupStep("documents de la 1.x") { documents.refresh() }
            val isDone = attempt.await()
            if (!isInTime) startupStep("documents de la 1.x, après la reprise") { documents.catchUp() }
            if (isDone == true) startupStep("restes de la 1.x") { leftovers.eraseUseless() }
        }
    }

    private companion object {
        /** Un Keystore muet ne rend jamais la main : passé ce délai, les documents se montrent sans attendre la reprise. */
        val PATIENCE = 10.seconds
    }
}
