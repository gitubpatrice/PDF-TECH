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
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.OutputFile
import com.pdftech.pdf_tech.engine.contract.OutputKind
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Modification
import com.pdftech.pdf_tech.engine.document.ModificationKind
import com.pdftech.pdf_tech.engine.document.SaveMode
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JobScope
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ce que fait la sonde, l'outil de Pivoter : il se lit dans un fichier que le test dépose dans l'espace de travail de la
 * demande ([workspaceIn]), comme l'appli y dépose les gros paramètres. La sonde ne tourne qu'à `run`, sur un document
 * que la vraie tâche a ouvert et jugé.
 */
internal enum class Probe {
    DONE {
        override fun act(input: InputRef, job: JobScope) = done("out.pdf")
    },
    REFUSED {
        override fun act(input: InputRef, job: JobScope) = Outcome.Refused(listOf(Refusal.Unreadable))
    },

    /** Une valeur de deux mégaoctets environ : plus que n'en porte un appel `oneway`. */
    HUGE {
        override fun act(input: InputRef, job: JobScope) =
            Outcome.Done(Outputs(List(HUGE_OUTPUTS) { OutputFile("f".repeat(LONGEST_NAME), OutputKind.PDF) }))
    },
    BUG {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> = error("sonde")
    },
    PROGRESS {
        override fun act(input: InputRef, job: JobScope) = pages(job, stepMillis = 5)
    },

    /** Comme [PROGRESS], en trois secondes environ, et en lisant l'annulation : une tâche longue et saine. */
    SLOW {
        override fun act(input: InputRef, job: JobScope) = pages(job, stepMillis = 75)
    },

    /** Ouvre son entrée une fois de plus, et la lit. */
    READ_INPUT {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            val size = ParcelFileDescriptor.AutoCloseInputStream(job.openInput(input)).use { it.readBytes().size }
            return done("size-$size")
        }
    },

    /** Demande une entrée que la demande ne nomme pas. */
    READ_UNDECLARED {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.openInput(InputRef(input.index + 1))
            return done("out.pdf")
        }
    },

    /** Ouvre son entrée une fois de plus, et ne la ferme pas. */
    LEAK_INPUT {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.openInput(input)
            return done("out.pdf")
        }
    },
    BAD_PROGRESS {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.progress(2, 4)
            job.progress(1, 4)
            return done("out.pdf")
        }
    },

    /** Rend ce que `scratch/` contient pendant que le document est ouvert, hors ce que la sonde y laisse. */
    LOOKS_IN_SCRATCH {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            val names = File(job.workspace.directory, Workspace.SCRATCH).list().orEmpty().filter { it != LEFTOVER }
            return Outcome.Done(Outputs(names.map { OutputFile(it, OutputKind.PDF) }))
        }
    },

    /** S'arrête au premier `checkpoint()` qui suit l'annulation. */
    PATIENT {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.progress(0, 1)
            waitForCancel(job)
            return done("out.pdf")
        }
    },

    /** Ne lit jamais l'annulation : un appel natif bloqué. */
    STUCK {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.progress(0, 1)
            Thread.sleep(LONG_MILLIS)
            return done("out.pdf")
        }
    },

    /** Annulée, elle manque de mémoire au lieu de s'arrêter. */
    OOM_WHEN_CANCELLED {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            job.progress(0, 1)
            try {
                waitForCancel(job)
            } catch (expected: JobCancelledException) {
                exhaustMemory()
            }
            return done("out.pdf")
        }
    },
    DIE {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> {
            Process.killProcess(Process.myPid())
            error("toujours vivant")
        }
    },
    OOM {
        override fun act(input: InputRef, job: JobScope): Outcome<ToolValue> = exhaustMemory()
    },

    /** Rend le nombre de binders du service créés dans ce processus. */
    BINDERS {
        override fun act(input: InputRef, job: JobScope) = done("binders-${ProbeService.binders.get()}")
    },
    ;

    abstract fun act(input: InputRef, job: JobScope): Outcome<ToolValue>

    /**
     * Un espace de travail neuf, créé sous le cache de [context] comme l'appli le crée (R-21), où la sonde lira ce
     * qu'elle doit faire.
     */
    fun workspaceIn(context: Context): WorkspaceRef {
        val workspace = WorkspaceRef("sonde-${UUID.randomUUID()}")
        val directory = File(Workspaces.rootIn(context.cacheDir), workspace.name)
        check(directory.mkdirs()) { "espace de travail non créé" }
        File(directory, ProbeTools.BEHAVIOUR).writeText(name)
        return workspace
    }

    /** Pivoter, sur [workspace], que [workspaceIn] a préparé pour cette sonde. */
    fun request(workspace: WorkspaceRef, input: InputRef = InputRef(0), password: Password? = null): RotatePages =
        RotatePages(input, workspace, Rotation.QUARTER, password)
}

/**
 * Le répartiteur de la sonde : Pivoter, jugé par la vraie tâche sur un document, puis la sonde à la place de l'outil.
 * Deux à la fois dans ce processus, c'est deux voies « outil » : la sonde le refuse, et la tâche finit en
 * `Failed(Internal)`. Chaque fois qu'elle tourne, elle laisse [RAN] dans l'espace, qui dit le mode d'enregistrement
 * qu'elle a reçu (un refus ne doit pas l'y trouver), et [LEFTOVER] dans `scratch/`, comme un outil qui y laisserait un
 * fichier : la fin de l'étape doit le retirer, quelle qu'en soit l'issue.
 */
internal object ProbeTools : ToolDispatcher {
    const val PAGES = 40

    /** Le fichier de l'espace de travail qui dit ce que fait la sonde. */
    const val BEHAVIOUR = "sonde"

    /** La marque que la sonde a tourné, et le mode qu'elle a reçu. */
    const val RAN = "sonde-a-tourne"
    private val ROTATION = Modification(setOf(ModificationKind.ROTATE))
    private val busy = AtomicBoolean(false)

    override fun route(request: ToolRequest<*>): DocumentWork<ToolValue> = when (request) {
        is RotatePages -> DocumentWork(request, ROTATION) { _, mode, job -> act(request.input, mode, job) }
    }

    private fun act(input: InputRef, mode: SaveMode, job: JobScope): Outcome<ToolValue> {
        check(busy.compareAndSet(false, true)) { "deux outils à la fois" }
        try {
            val workspace = job.workspace.directory
            File(workspace, RAN).writeText(mode.name)
            File(workspace, "${Workspace.SCRATCH}/$LEFTOVER").writeBytes(ByteArray(LEFTOVER_BYTES))
            return Probe.valueOf(File(workspace, BEHAVIOUR).readText()).act(input, job)
        } finally {
            busy.set(false)
        }
    }
}

/** Ce que la sonde laisse dans `scratch/`. */
private const val LEFTOVER = "reste"
private const val LEFTOVER_BYTES = 4_096
private const val LONG_MILLIS = 60_000L
private const val HUGE_OUTPUTS = 8_000
private const val LONGEST_NAME = 128

private fun done(name: String) = Outcome.Done(Outputs(listOf(OutputFile(name, OutputKind.PDF))))

private fun pages(job: JobScope, stepMillis: Long): Outcome<ToolValue> {
    for (page in 0..ProbeTools.PAGES) {
        job.checkpoint()
        job.progress(page, ProbeTools.PAGES)
        Thread.sleep(stepMillis)
    }
    return done("out.pdf")
}

/** Lit l'annulation jusqu'à ce qu'elle vienne (`JobCancelledException`), ou une minute. */
private fun waitForCancel(job: JobScope) {
    val until = System.nanoTime() + LONG_MILLIS * 1_000_000
    while (System.nanoTime() < until) {
        job.checkpoint()
        Thread.sleep(10)
    }
}

private fun exhaustMemory(): Nothing {
    val hoard = ArrayList<ByteArray>()
    while (true) hoard += ByteArray(16 * 1024 * 1024)
}

/**
 * Le service de la sonde, dans le processus `:probe` : le vrai binder, un délai de grâce court. Un binder par instance
 * du `Service`, comme `PdfService` de Read Files Tech : Android en recrée une à chaque liaison qui suit une déliaison.
 * PdfBox n'y garde rien en mémoire : chaque document ouvert déborde dans le `scratch/` de sa demande, ce que les tests
 * regardent, sans un document de plus de 32 Mio.
 */
class ProbeService : Service() {
    private val binder by lazy {
        binders.incrementAndGet()
        EngineBinder(ProbeTools, Workspaces(Workspaces.rootIn(cacheDir), mainMemoryBytes = 0), GRACE_MILLIS)
    }

    /** Les ressources de PdfBox, que la vraie tâche emploie dans ce processus, comme le fera le service de `:pdf`. */
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }

    override fun onBind(intent: Intent): IBinder = binder

    internal companion object {
        const val GRACE_MILLIS = 1_000L
        val binders = AtomicInteger()
    }
}

/**
 * Un second client, dans le processus `:orphan` : lié, il fait le plan de la tâche que nomme son intention ([PROBE]),
 * sur l'espace ([WORKSPACE]) et le document ([INPUT]) que le test a préparés, l'exécute, et laisse une marque dès
 * qu'elle tourne. Le test le tue alors, et regarde ce que devient `:probe`.
 *
 * Une fois seulement : Android relance un service lié qu'on a tué, et un second orphelin occuperait la voie « outil »
 * de `:probe` pour les tests suivants (vu sur l'API 26). Relancé, il trouve la marque, et ne fait rien.
 */
class OrphanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent): IBinder {
        if (startedMarker(this).exists()) return Binder()
        val probe = Probe.valueOf(checkNotNull(intent.getStringExtra(PROBE)))
        val request = probe.request(WorkspaceRef(checkNotNull(intent.getStringExtra(WORKSPACE))))
        val document = File(checkNotNull(intent.getStringExtra(INPUT)))
        val jobs = EngineJobs(this, ComponentName(this, ProbeService::class.java), Dispatchers.IO, scope)
        val inputs = InputOpener {
            InputOpening.Opened(ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY))
        }
        scope.launch {
            val plan = jobs.check(request, inputs) as Outcome.Done
            // La collecte ne se quitte pas (elle annulerait la tâche) : elle dure jusqu'à ce qu'on tue ce processus.
            jobs.run(plan.value.accept(emptySet()), inputs).collect { event ->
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
        const val PROBE = "probe"
        const val WORKSPACE = "workspace"
        const val INPUT = "input"

        fun startedMarker(context: Context) = File(context.cacheDir, "orphan-started")
    }
}
