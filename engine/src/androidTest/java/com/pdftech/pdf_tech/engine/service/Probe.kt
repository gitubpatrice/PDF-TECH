package com.pdftech.pdf_tech.engine.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.job.JobScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Ce que fait la sonde. Il se lit dans le nom de l'espace de travail de la demande : le seul champ libre d'une demande
 * de test, que le moteur ne résout pas encore.
 */
internal enum class Probe {
    DONE,
    REFUSED,
    BUG,
    PROGRESS,
    READ_INPUT,
    BAD_PROGRESS,

    /** S'arrête au premier `checkpoint()` qui suit l'annulation. */
    PATIENT,

    /** Ne lit jamais l'annulation : un appel natif bloqué. */
    STUCK,
    DIE,
    OOM,
    ;

    fun request(): RotatePages = RotatePages(InputRef(0), WorkspaceRef(name), Rotation.QUARTER)
}

/** Les outils de la sonde : le vrai binder du service les exécute comme des outils. */
internal object ProbeTools : ToolDispatcher {
    const val PAGES = 40
    private const val LONG_MILLIS = 60_000L

    override fun run(request: ToolRequest<*>, job: JobScope): Outcome<ToolValue> =
        when (Probe.valueOf(request.workspace.name)) {
            Probe.DONE -> done("out.pdf")
            Probe.REFUSED -> Outcome.Refused(listOf(Refusal.Unreadable))
            Probe.BUG -> error("sonde")
            Probe.PROGRESS -> {
                for (page in 0..PAGES) {
                    job.checkpoint()
                    job.progress(page, PAGES)
                    Thread.sleep(5)
                }
                done("out.pdf")
            }
            Probe.READ_INPUT -> {
                val size = ParcelFileDescriptor.AutoCloseInputStream(job.openInput(request.inputs.single())).use {
                    it.readBytes().size
                }
                done("size-$size")
            }
            Probe.BAD_PROGRESS -> {
                job.progress(2, 4)
                job.progress(1, 4)
                done("out.pdf")
            }
            Probe.PATIENT -> {
                job.progress(0, 1)
                val until = System.nanoTime() + LONG_MILLIS * 1_000_000
                while (System.nanoTime() < until) {
                    job.checkpoint()
                    Thread.sleep(10)
                }
                done("out.pdf")
            }
            Probe.STUCK -> {
                job.progress(0, 1)
                Thread.sleep(LONG_MILLIS)
                done("out.pdf")
            }
            Probe.DIE -> {
                Process.killProcess(Process.myPid())
                error("toujours vivant")
            }
            Probe.OOM -> exhaustMemory()
        }

    private fun done(name: String) = Outcome.Done(Outputs(listOf(OutputFile(name, OutputKind.PDF))))

    private fun exhaustMemory(): Nothing {
        val hoard = ArrayList<ByteArray>()
        while (true) hoard += ByteArray(16 * 1024 * 1024)
    }
}

/** Le service de la sonde, dans le processus `:probe` : le vrai binder, un délai de grâce court. */
class ProbeService : Service() {
    private val binder by lazy { EngineBinder(ProbeTools, graceMillis = GRACE_MILLIS) }

    override fun onBind(intent: Intent): IBinder = binder

    internal companion object {
        const val GRACE_MILLIS = 1_000L
    }
}

/**
 * Un second client, dans le processus `:orphan` : lié, il lance une tâche qui ne rend jamais la main, et laisse une
 * marque dès qu'elle tourne. Le test le tue alors, et regarde `:probe` s'arrêter seul.
 *
 * Une fois seulement : Android relance un service lié qu'on a tué, et un second orphelin occuperait la voie « outil »
 * de `:probe` pour les tests suivants (vu sur l'API 26). Relancé, il trouve la marque, et ne fait rien.
 */
class OrphanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent): IBinder {
        if (startedMarker(this).exists()) return Binder()
        val jobs = EngineJobs(this, ComponentName(this, ProbeService::class.java), Dispatchers.IO, scope)
        val none = InputOpener { InputOpening.Unavailable(InputProblem.NOT_FOUND) }
        scope.launch {
            // La collecte ne se quitte pas (elle annulerait la tâche) : elle dure jusqu'à ce qu'on tue ce processus.
            jobs.run(Probe.STUCK.request(), none).collect { event ->
                if (event is JobEvent.Progress) startedMarker(this@OrphanService).createNewFile()
            }
        }
        return Binder()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        fun startedMarker(context: Context) = File(context.cacheDir, "orphan-started")
    }
}
