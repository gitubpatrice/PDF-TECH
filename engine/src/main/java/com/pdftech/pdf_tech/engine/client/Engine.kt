package com.pdftech.pdf_tech.engine.client

import android.content.ComponentName
import android.content.Context
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Le moteur, vu de l'appli (docs/03-ARCHITECTURE.md §4 ; D-063, A1) : ses tâches et ses sessions, qui tournent dans
 * `:pdf`. Tout échec y est une valeur ([Outcome]) ; seule l'annulation est une exception, celle de la coroutine.
 *
 * L'appli en a un seul ([create]). Rien ne le ferme : `:pdf` n'est lié que pendant une tâche ou une session (A2).
 */
public interface Engine {
    /**
     * Le plan de [request] : ce qui la refuse, ou ses termes, que l'écran montre avant d'exécuter. Aucune sortie. [inputs]
     * ouvre ses entrées, une à une, quand `:pdf` les demande.
     */
    public suspend fun <V : ToolValue> check(request: ToolRequest<V>, inputs: InputOpener): Outcome<Plan<V>>

    /**
     * Exécute [plan] à la collecte : sa progression, puis son issue, toujours le dernier événement. Quitter la collecte
     * annule la tâche. Un plan accepté ne sert qu'une fois : après une issue sans sortie, un nouvel accord (`Plan.accept`).
     */
    public fun <V : ToolValue> run(plan: AcceptedPlan<V>, inputs: InputOpener): Flow<JobEvent<V>>

    /**
     * Ouvre [input], avec [password], dans [workspace], créé pour cette seule session : la session, ou ce qui l'a refusée
     * ou empêchée. [analysis] demande l'analyse du document, pour son texte, sa recherche et ses annotations : la
     * visionneuse la veut, un écran de vignettes non. L'espace revient à l'appli après un refus, un échec, ou la fin de la
     * session ([com.pdftech.pdf_tech.engine.contract.SessionState.Ended]).
     */
    public suspend fun openSession(
        input: InputRef,
        password: Password?,
        workspace: WorkspaceRef,
        analysis: Boolean,
        inputs: InputOpener,
    ): Outcome<Session>

    public companion object {
        /**
         * Le temps qu'une tâche annulée peut encore écrire dans son espace, après quoi `:pdf` est arrêté (R-10) : un
         * espace qui ne s'efface pas d'abord s'efface alors.
         */
        public const val ABANDONED_JOB_MILLIS: Long = Frontier.GRACE_MILLIS

        /**
         * Le moteur de l'appli [context], un pour toute l'appli : il ne lie `:pdf` qu'une fois l'ancien lien délié, ce que
         * deux moteurs ne se diraient pas. [io] fait les appels qui bloquent ; [scope], la portée de l'appli, porte le
         * chien de garde, qui survit à l'écran quitté.
         */
        public fun create(context: Context, io: CoroutineDispatcher, scope: CoroutineScope): Engine {
            // Par son nom : `client` tourne dans le processus principal et ne voit rien de `service` (R-01).
            val process = EngineProcess(context, ComponentName(context, ENGINE_SERVICE))
            return ServiceEngine(EngineJobs(process, io, scope), EngineSessions(context, process, io, scope))
        }

        /**
         * Arrête un `:pdf` resté d'une vie précédente de l'appli [context], et attend sa mort : il lirait encore des
         * espaces que l'appli va purger (R-21). Au démarrage seulement, avant toute tâche. Faux s'il ne meurt pas à temps.
         */
        public suspend fun stopOrphan(context: Context): Boolean =
            stopOrphan(context, ComponentName(context, ENGINE_SERVICE))
    }
}

/** Le service de `:pdf`, tel que le manifeste du moteur le nomme. */
internal const val ENGINE_SERVICE = "com.pdftech.pdf_tech.engine.service.EngineService"

/** Le moteur servi par `:pdf` : ses tâches et ses sessions, sur un même processus. */
private class ServiceEngine(private val jobs: EngineJobs, private val sessions: EngineSessions) : Engine {
    override suspend fun <V : ToolValue> check(request: ToolRequest<V>, inputs: InputOpener): Outcome<Plan<V>> =
        jobs.check(request, inputs)

    override fun <V : ToolValue> run(plan: AcceptedPlan<V>, inputs: InputOpener): Flow<JobEvent<V>> = jobs.run(plan, inputs)

    override suspend fun openSession(
        input: InputRef,
        password: Password?,
        workspace: WorkspaceRef,
        analysis: Boolean,
        inputs: InputOpener,
    ): Outcome<Session> = sessions.open(input, password, workspace, analysis, inputs)
}
