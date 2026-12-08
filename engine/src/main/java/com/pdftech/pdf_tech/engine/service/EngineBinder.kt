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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Le service de `:pdf`, côté Binder (§3) : il admet les tâches, les donne à la voie « outil », et les annule. Il ne sert
 * que les processus de cette appli ([callerIsThisApp]).
 *
 * Si l'appli meurt pendant une tâche, celle-ci s'annule aussitôt ; si elle tourne encore après [graceMillis] (un appel
 * natif bloqué), `:pdf` s'arrête lui-même : orphelin, il garderait sa mémoire pour rien (§3).
 */
internal class EngineBinder(
    dispatcher: ToolDispatcher,
    private val graceMillis: Long = Frontier.GRACE_MILLIS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : IEngineService.Stub() {
    private val table = JobTable()
    private val lane = ToolLane(dispatcher, table)
    private val reaper = Executors.newSingleThreadScheduledExecutor { Thread(it, "pdf-reaper").apply { isDaemon = true } }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun pid(): Int = Process.myPid()

    override fun start(request: JobRequest, inputs: IInputSource, listener: IJobListener) {
        val job = RunningJob(request.id, request.request, inputs, listener, clock)
        when (table.admit(job)) {
            JobTable.Admission.ADMITTED ->
                if (job.watchClient { orphaned(job) }) {
                    lane.submit(job)
                } else {
                    // L'appli est déjà morte : personne n'attend cette tâche.
                    table.remove(job)
                }
            JobTable.Admission.CANCELLED_BEFORE -> job.finish(JobEnd.Cancelled)
            JobTable.Admission.DUPLICATE -> job.finish(JobEnd.Failed(Failure.Internal))
        }
    }

    override fun cancel(id: Long) = table.cancel(id)

    private fun orphaned(job: RunningJob) {
        job.cancel()
        reaper.schedule({ if (!job.finished) Process.killProcess(Process.myPid()) }, graceMillis, TimeUnit.MILLISECONDS)
    }
}
