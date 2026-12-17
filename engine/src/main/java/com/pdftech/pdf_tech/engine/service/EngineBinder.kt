package com.pdftech.pdf_tech.engine.service

import android.os.Parcel
import android.os.Process
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.callerIsThisApp
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.write.Workspaces

/**
 * Le service de `:pdf`, côté Binder (§3) : il admet les tâches, les donne à la voie « outil », et les annule. Il ne sert
 * que les processus de cette appli ([callerIsThisApp]).
 *
 * Si l'appli meurt pendant une tâche, celle-ci s'annule aussitôt ; si elle tourne encore après [graceMillis] (un appel
 * natif bloqué), `:pdf` s'arrête lui-même : orphelin, il garderait sa mémoire pour rien (§3). Après une tâche qui a
 * épuisé le moteur, aussi : le client l'arrête à la réception de l'issue, et s'il ne le fait pas, mort ou pas encore
 * relancé, `:pdf` ne refuserait pas moins tout ce qui suit ([ToolLane]).
 *
 * `start`, `openSession` et `pid` ne lèvent pas : une exception d'un type connu repasserait la frontière, et ferait
 * échouer la collecte dans l'appli. Ils restent triviaux ; la matrice de contrat fait traverser chaque demande (§15).
 *
 * Les espaces de travail des demandes sont dans [workspaces] (R-17).
 *
 * Il ouvre aussi les sessions de la visionneuse (D-062, B) : leurs documents, par [raster] ; une ouverture qui ne
 * trouve pas de place attend au plus [placeWaitMillis] qu'une session fermée la rende (B3). Ses tâches et ses ouvertures
 * de session partagent la table des annulations : un identifiant vient du client, qui les tire d'une seule suite.
 */
internal class EngineBinder(
    dispatcher: ToolDispatcher,
    private val workspaces: Workspaces,
    private val graceMillis: Long = Frontier.GRACE_MILLIS,
    private val time: ServiceTime = SystemServiceTime,
    raster: RasterOpener = PdfRendererOpener,
    placeWaitMillis: Long = Frontier.RENDER_MILLIS,
) : IEngineService.Stub() {
    private val table = JobTable()
    private val lane = ToolLane(dispatcher, onExhausted = { stopAfterGrace { true } })
    private val sessions = SessionSupport(workspaces, raster, placeWaitMillis)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun pid(): Int = Process.myPid()

    override fun start(request: JobRequest, inputs: IInputSource, listener: IJobListener) {
        val job = RunningJob(request, inputs, listener, workspaces, time, forget = table::remove)
        when {
            // Deux tâches sous un même identifiant : une erreur de programmation du client.
            !table.admit(job) -> job.finish(JobEnd.Failed(Failure.Internal))
            job.watchClient { orphaned(job) } -> lane.submit(job)
            // L'appli est déjà morte : personne n'attend cette tâche.
            else -> job.finish(JobEnd.Cancelled)
        }
    }

    override fun cancel(id: Long) = table.cancel(id)

    override fun openSession(request: SessionRequest, inputs: IInputSource, listener: ISessionListener) {
        val session = ServedSession(
            request,
            inputs,
            listener,
            sessions,
            forget = table::remove,
            stopAfterGrace = ::stopAfterGrace,
        )
        when {
            // Deux ouvertures sous un même identifiant : une erreur de programmation du client.
            !table.admit(session) -> session.refuse(JobEnd.Failed(Failure.Internal))
            // L'appli est déjà morte : personne n'attend cette session.
            !session.start() -> table.remove(session)
        }
    }

    private fun orphaned(job: RunningJob) {
        job.cancel()
        stopAfterGrace { !job.finished }
    }

    /** Arrête `:pdf` après [graceMillis], si [still] le veut encore. */
    private fun stopAfterGrace(still: () -> Boolean) =
        time.later(graceMillis) { if (still()) Process.killProcess(Process.myPid()) }
}
