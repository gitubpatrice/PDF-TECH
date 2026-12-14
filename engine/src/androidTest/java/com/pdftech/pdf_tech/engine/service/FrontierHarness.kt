package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.InputFingerprint
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ce que partagent les tests de la frontière (docs/03-ARCHITECTURE.md §3, §5, §6, §13, §18 étapes 2, 2.3 et 2.4) :
 * le processus du test tient la place de l'appli, `:probe` celle de `:pdf`, avec le vrai binder du service. Chaque
 * tâche fait son plan (`check`) puis l'exécute (`run`) sur un PDF du corpus, que la vraie tâche sur un document copie,
 * ouvre, juge et enregistre (D-057) ; la sonde ([ProbeTools]) tient la place de l'outil.
 *
 * Trois classes s'en servent : [FrontierTest] (le contrat d'un processus à l'autre, l'annulation, les morts),
 * [DocumentStageTest] (les étapes d'une tâche sur un document) et [InputsTest] (les entrées de l'appli et leur copie).
 * [EngineServiceTest] le fait sur le vrai service ([serviceClass]), dans `:pdf`, avec ses vrais outils.
 */
internal abstract class FrontierHarness(serviceClass: Class<out Service> = ProbeService::class.java) {
    protected val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    protected val service = ComponentName(context, serviceClass)
    protected val jobs = engineJobs(GRACE_MILLIS)
    private val workspaces = CopyOnWriteArrayList<WorkspaceRef>()

    /** Le document des demandes : sain, ni signé ni chiffré ; Pivoter le réécrit sans rien à accepter. */
    protected val document: File = Corpus.file(PLAIN)
    protected val readsDocument = opener(document)

    /** L'appli supprime les espaces de travail de ses demandes (R-21). */
    @After
    fun tearDown() {
        jobs.close()
        scope.cancel()
        workspaces.forEach { directoryOf(it).deleteRecursively() }
    }

    protected fun engineJobs(graceMillis: Long) = EngineJobs(context, service, Dispatchers.IO, scope, graceMillis)

    /** Un espace de travail neuf pour [probe], que [tearDown] supprime. */
    protected fun workspaceOf(probe: Probe): WorkspaceRef = probe.workspaceIn(context).also(::removedAtTheEnd)

    /** Un espace de travail vide, comme l'appli le crée pour une demande ; [tearDown] le supprime. */
    protected fun newWorkspace(): WorkspaceRef = WorkspaceRef("tache-${UUID.randomUUID()}").also { workspace ->
        check(directoryOf(workspace).mkdirs()) { "espace de travail non créé" }
        removedAtTheEnd(workspace)
    }

    /**
     * Une tâche de la sonde faite dans ce processus, hors du service, pour voir ce que fait sa fin ; [time] est
     * l'heure et les rendez-vous de sa progression.
     */
    protected fun jobInThisProcess(listener: IJobListener, time: ServiceTime = SystemServiceTime) = RunningJob(
        JobRequest(id = 1, Probe.DONE.request(workspaceOf(Probe.DONE)), JobStage.Check),
        InputSource(listOf(InputRef(0)), readsDocument),
        listener,
        Workspaces(Workspaces.rootIn(context), AndroidDiskSpace(context.getSystemService(StorageManager::class.java))),
        time,
        forget = {},
    )

    /** [workspace], que [tearDown] supprimera s'il existe alors. */
    protected fun removedAtTheEnd(workspace: WorkspaceRef) {
        workspaces += workspace
    }

    protected fun request(probe: Probe, input: InputRef = InputRef(0), password: Password? = null): RotatePages =
        probe.request(workspaceOf(probe), input, password)

    protected fun outcome(probe: Probe, inputs: InputOpener = readsDocument, on: EngineJobs = jobs): Outcome<Outputs> =
        outcome(request(probe), inputs, on)

    /** Le plan de [request], puis, s'il tient, son exécution, ses conséquences acceptées : l'issue de la dernière étape. */
    protected fun outcome(
        request: RotatePages,
        inputs: InputOpener = readsDocument,
        on: EngineJobs = jobs,
    ): Outcome<Outputs> = when (val plan = plan(request, inputs, on)) {
        is Outcome.Done -> finished(events(plan.value.acceptingAll(), inputs, on))
        is Outcome.Refused -> plan
        is Outcome.Failed -> plan
    }

    protected fun plan(
        request: RotatePages,
        inputs: InputOpener = readsDocument,
        on: EngineJobs = jobs,
        timeoutMillis: Long = TIMEOUT_MILLIS,
    ) = runBlocking {
        withTimeout(timeoutMillis) { on.check(request, inputs) }
    }

    /** Le plan de [request], qui doit tenir, ses conséquences acceptées. */
    protected fun accepted(request: RotatePages, on: EngineJobs = jobs): AcceptedPlan<Outputs> =
        (plan(request, readsDocument, on) as Outcome.Done).value.acceptingAll()

    protected fun events(
        plan: AcceptedPlan<Outputs>,
        inputs: InputOpener = readsDocument,
        on: EngineJobs = jobs,
        timeoutMillis: Long = TIMEOUT_MILLIS,
    ) = runBlocking {
        withTimeout(timeoutMillis) { on.run(plan, inputs).toList() }
    }

    protected fun finished(events: List<JobEvent<Outputs>>): Outcome<Outputs> =
        (events.last() as JobEvent.Finished).outcome

    protected fun Plan<Outputs>.acceptingAll(): AcceptedPlan<Outputs> = accept(terms.consequences)

    /**
     * Lance la tâche et quitte la collecte à sa première progression dans l'outil ([isInTheTool]) : la sonde tourne, et
     * le client l'annule.
     */
    protected fun leaveOnFirstProgress(
        probe: Probe,
        on: EngineJobs = jobs,
        workspace: WorkspaceRef = workspaceOf(probe),
    ) {
        val plan = accepted(probe.request(workspace), on)
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) {
                on.run(plan, readsDocument).first { it.isInTheTool() }
            }
        }
    }

    protected fun opener(file: File, mode: Int = ParcelFileDescriptor.MODE_READ_ONLY) = InputOpener {
        InputOpening.Opened(ParcelFileDescriptor.open(file, mode))
    }

    /** [opener], et le nombre de fois que le moteur le fait appeler. */
    protected fun counting(opener: InputOpener): Pair<AtomicInteger, InputOpener> {
        val asked = AtomicInteger()
        return asked to InputOpener { input ->
            asked.incrementAndGet()
            opener.open(input)
        }
    }

    protected fun fingerprintOf(bytes: ByteArray) =
        InputFingerprint(bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes).toHexString())

    protected fun ByteArray.startsWith(prefix: ByteArray) =
        size >= prefix.size && copyOf(prefix.size).contentEquals(prefix)

    protected fun directoryOf(workspace: WorkspaceRef) = File(Workspaces.rootIn(context), workspace.name)

    protected fun contentsOf(workspace: WorkspaceRef): List<String> = directoryOf(workspace).list().orEmpty().toList()

    protected fun scratchOf(workspace: WorkspaceRef): List<String> =
        checkNotNull(File(directoryOf(workspace), Workspace.SCRATCH).list()) { "scratch/ absent" }.toList()

    /** La copie de l'entrée que le moteur a faite dans l'espace. */
    protected fun copyIn(workspace: WorkspaceRef) =
        File(directoryOf(workspace), "${Workspace.INPUT}/${InputCopy.NAME}")

    /** Le document que l'étape `run` a écrit. */
    protected fun outputIn(workspace: WorkspaceRef): ByteArray =
        File(directoryOf(workspace), "${Workspace.OUT}/$OUTPUT").readBytes()

    /** Les sorties de [workspace], finies ou en cours ; aucune si `out/` n'existe pas. */
    protected fun outputsIn(workspace: WorkspaceRef): List<String> =
        File(directoryOf(workspace), Workspace.OUT).list().orEmpty().toList()

    protected fun ranIn(workspace: WorkspaceRef): Boolean = File(directoryOf(workspace), ProbeTools.RAN).exists()

    /** Ce que la sonde a vu, une ligne par chose. */
    protected fun seenIn(workspace: WorkspaceRef): List<String> =
        File(directoryOf(workspace), ProbeTools.SEEN).readText().lines().filter(String::isNotEmpty)

    protected fun pidOf(suffix: String): Int? = context.getSystemService(ActivityManager::class.java)
        .runningAppProcesses
        ?.firstOrNull { it.processName == context.packageName + suffix }
        ?.pid

    protected fun waitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val until = System.nanoTime() + timeoutMillis * 1_000_000
        while (System.nanoTime() < until) {
            if (condition()) return true
            Thread.sleep(POLL_MILLIS)
        }
        return condition()
    }

    companion object {
        const val PROBE = ":probe"
        const val GRACE_MILLIS = 1_000L
        const val MARGIN_MILLIS = 1_000L
        const val WAITING_MILLIS = 300L
        const val TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 50L

        /** Le nom de la sortie d'un outil sur un document. */
        const val OUTPUT = "document.pdf"

        // Les documents du corpus (corpus/README.md), et ce que Pivoter leur fait (corpus/p6/plan.json).
        /** Ni signé ni chiffré : réécrit, rien à accepter. */
        const val PLAIN = "texte-latin.pdf"

        /** Ni signé ni chiffré, autre que [PLAIN] : mêmes termes, autres octets. */
        const val SAME_TERMS = "tailles-variees.pdf"

        /** « Ajouts seulement » sans signature : ajout, historique gardé à accepter. */
        const val APPEND_ONLY = "p6/ajouts-seulement.pdf"

        /** Signé : ajout, la version signée gardée (un avis). */
        const val SIGNED = "p6/approbation.pdf"

        /** Certifié P = 1 : refusé. */
        const val CERTIFIED = "p6/certifie-p1.pdf"

        /** AES-128, à mot de passe utilisateur, qui ne lui permet pas l'assemblage. */
        const val ENCRYPTED = "chiffre-aes-128.pdf"

        /** Signé, un verrou `Exclude` qui verrouille tout champ autre que « libre ». */
        const val ALL_FIELDS_LOCKED = "limites/verrous-multiples.pdf"
    }
}
