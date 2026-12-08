package com.pdftech.pdf_tech.engine.service

import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.callerIsThisApp
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.write.Workspaces
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Le service de `:pdf`, côté Binder (§3) : il admet les tâches, les donne à la voie « outil », et les annule. Il ne sert
 * que les processus de cette appli ([callerIsThisApp]).
 *
 * Si l'appli meurt pendant une tâche, celle-ci s'annule aussitôt ; si elle tourne encore après [graceMillis] (un appel
 * natif bloqué), `:pdf` s'arrête lui-même : orphelin, il garderait sa mémoire pour rien (§3).
 *
 * `start` et `pid` ne lèvent pas : une exception d'un type connu repasserait la frontière, et ferait échouer la collecte
 * dans l'appli. Ils restent triviaux ; la matrice de contrat fait traverser chaque demande (§15).
 *
 * Les espaces de travail des demandes sont dans [workspaces] (R-17).
 */
internal class EngineBinder(
    dispatcher: ToolDispatcher,
    private val workspaces: Workspaces,
    private val graceMillis: Long = Frontier.GRACE_MILLIS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : IEngineService.Stub() {
    private val table = JobTable()
    private val lane = ToolLane(dispatcher)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun pid(): Int = Process.myPid()

    override fun start(request: JobRequest, inputs: IInputSource, listener: IJobListener) {
        val job = RunningJob(request, inputs, listener, workspaces, clock, forget = table::remove)
        when {
            // Deux tâches sous un même identifiant : une erreur de programmation du client.
            !table.admit(job) -> job.finish(JobEnd.Failed(Failure.Internal))
            job.watchClient { orphaned(job) } -> lane.submit(job)
            // L'appli est déjà morte : personne n'attend cette tâche.
            else -> job.finish(JobEnd.Cancelled)
        }
    }

    override fun cancel(id: Long) = table.cancel(id)

    private fun orphaned(job: RunningJob) {
        job.cancel()
        reaper.schedule({ if (!job.finished) Process.killProcess(Process.myPid()) }, graceMillis, TimeUnit.MILLISECONDS)
    }

    private companion object {
        /** Un fil pour tout le processus, comme celui de la voie ([ToolLane]) : un binder neuf n'en crée pas d'autre. */
        val reaper: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { Thread(it, "pdf-reaper").apply { isDaemon = true } }
    }
}
