package com.pdftech.pdf_tech.engine.client

import android.content.Context
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/**
 * Les sessions de la visionneuse, côté appli (D-062, B) : [open] ouvre un document dans `:pdf`, pour en rendre les
 * pages jusqu'à sa fermeture. L'ouverture est une tâche de `:pdf` : elle s'annule comme une tâche, sous le même chien
 * de garde ([abandon]) ; chaque session ouverte est ensuite un usager de [process] jusqu'à sa fin, ses rendus ont
 * [renderMillis] pour rendre la main, et sa fermeture [graceMillis] pour aboutir ([SessionCalls]). Les espaces de
 * travail sont ceux de l'appli [context] : une mort de `:pdf` s'y lit (B.3).
 */
internal class EngineSessions(
    context: Context,
    private val process: EngineProcess,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val graceMillis: Long = Frontier.GRACE_MILLIS,
    renderMillis: Long = Frontier.RENDER_MILLIS,
) {
    private val app = context.applicationContext
    private val calls = SessionCalls(io, scope, renderMillis, graceMillis)

    /**
     * Ouvre [input], avec [password], dans [workspace], l'espace de travail que l'appli a créé pour cette seule session
     * (B4) : la session, ou ce qui l'a refusée (deux sessions déjà ouvertes, un document illisible…), ou ce qui l'a
     * empêchée (`:pdf` arrêté, l'entrée indisponible…). [inputs] ouvre l'entrée quand `:pdf` la demande.
     *
     * [analysis] demande l'analyse du document (B.4, point 2) : la visionneuse la veut, un écran de vignettes ou un
     * compte de pages non, et ne prend pas la place analysée. Sans elle, la session est aussitôt
     * [com.pdftech.pdf_tech.engine.contract.SessionState.RenderOnly].
     *
     * Une coroutine annulée pendant l'ouverture l'annule ; une session qui s'ouvre quand même se ferme aussitôt.
     * L'espace de travail revient à l'appli, qui l'efface, après un refus ou un échec, ou à la fin de la session
     * ([com.pdftech.pdf_tech.engine.contract.SessionState.Ended]).
     */
    suspend fun open(
        input: InputRef,
        password: Password?,
        workspace: WorkspaceRef,
        analysis: Boolean,
        inputs: InputOpener,
    ): Outcome<Session> {
        val use = process.acquire()
        val link = process.link()
        val id = process.newId()
        val listener = SessionListener(link)
        val source = InputSource(listOf(input), inputs)
        val mark = RenderMark(workspace.directoryIn(app))
        val engineStopped = link.whenStopped { cause -> listener.engineStopped { mark.blamedFor(cause) != null } }
        var started = false
        var outcome: Outcome<Session>? = null
        try {
            // Assigné dans le bloc : une coroutine annulée au retour de l'appel sait qu'il est parti.
            withContext(io) {
                val request = SessionRequest(id, input, password, workspace, analysis)
                started = link.submit { it.openSession(request, source, listener) }
            }
            if (!started) listener.engineStopped { false }
            outcome = when (val opening = listener.opening.await()) {
                is SessionOpening.Opened -> Outcome.Done(ClientSession(opening, link, listener, mark, calls, use))
                is SessionOpening.NotOpened -> opening.toOutcome()
            }
            return outcome
        } finally {
            engineStopped.dispose()
            source.close()
            when {
                // La session est l'usager de `:pdf`, jusqu'à sa fin.
                outcome is Outcome.Done -> Unit
                outcome != null || !started -> use.close()
                else -> scope.abandon(link, listener.opening, graceMillis, { link.cancel(id) }) { opening ->
                    (opening as? SessionOpening.Opened)?.discard()
                    use.close()
                }
            }
        }
    }
}
