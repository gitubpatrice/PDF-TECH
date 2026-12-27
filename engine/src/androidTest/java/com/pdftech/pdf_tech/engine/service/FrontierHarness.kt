package com.pdftech.pdf_tech.engine.service

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.Passwords
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Ce que partagent les tests de la frontière (docs/03-ARCHITECTURE.md §3, §5, §6, §13, §18 étapes 2, 2.3 et 2.4) :
 * le processus du test tient la place de l'appli, `:probe` celle de `:pdf`, avec le vrai binder du service. Chaque
 * tâche fait son plan (`check`) puis l'exécute (`run`) sur un PDF du corpus, que la vraie tâche sur un document copie,
 * ouvre, juge et enregistre (D-057) ; la sonde ([ProbeTools]) tient la place de l'outil.
 *
 * Les tests de la frontière s'en servent, dont [FrontierTest] (le contrat d'un processus à l'autre, l'annulation, les
 * morts), [DocumentStageTest] (les étapes d'une tâche sur un document), [InputsTest] (les entrées de l'appli et leur
 * copie) et [SessionHarness], la base des tests des sessions de la visionneuse. [EngineServiceTest] le fait sur le
 * vrai service ([serviceClass]), dans `:pdf`, avec ses vrais outils.
 */
internal abstract class FrontierHarness(serviceClass: Class<out Service> = ProbeService::class.java) {
    protected val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    protected val service = ComponentName(context, serviceClass)
    private val held = CopyOnWriteArrayList<AutoCloseable>()
    protected val jobs = engineJobs(GRACE_MILLIS)
    private val workspaces = CopyOnWriteArrayList<WorkspaceRef>()

    /** Le document des demandes : sain, ni signé ni chiffré ; Pivoter le réécrit sans rien à accepter. */
    protected val document: File = Corpus.file(PLAIN)
    protected val readsDocument = opener(document)

    /** L'appli supprime les espaces de travail de ses demandes (R-21). */
    @After
    fun tearDown() {
        held.forEach(AutoCloseable::close)
        scope.cancel()
        workspaces.forEach { directoryOf(it).deleteRecursively() }
    }

    /**
     * Un client de [process], par défaut un processus à lui du service de la classe, tenu jusqu'à la fin du test
     * ([heldByTheTest]), qui laisse [graceMillis] à une tâche annulée.
     */
    protected fun engineJobs(graceMillis: Long, process: EngineProcess = EngineProcess(context, service).heldByTheTest()) =
        EngineJobs(process, Dispatchers.IO, scope, graceMillis)

    /**
     * Ce processus, dont le test est un usager jusqu'à sa fin. Entre deux tâches, le client ne tient plus rien (D-063,
     * A2), et Android peut alors reprendre `:probe` : un test qui en compare le pid d'une tâche à l'autre le tient.
     */
    protected fun EngineProcess.heldByTheTest(): EngineProcess = also { held += it.acquire() }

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
        Workspaces(WorkspaceRef.rootIn(context), DiskSpace.of(context)),
        time,
        forget = {},
    )

    /** [workspace], que [tearDown] supprimera s'il existe alors. */
    protected fun removedAtTheEnd(workspace: WorkspaceRef) {
        workspaces += workspace
    }

    protected fun request(probe: Probe, input: InputRef = InputRef(0), passwords: Passwords = Passwords()): RotatePages =
        probe.request(workspaceOf(probe), input, passwords)

    protected fun outcome(probe: Probe, inputs: InputOpener = readsDocument, on: EngineJobs = jobs): Outcome<Outputs> =
        outcome(request(probe), inputs, on)

    /** Le plan de [request], puis, s'il tient, son exécution, ses conséquences acceptées : l'issue de la dernière étape. */
    protected fun outcome(
        request: RotatePages,
        inputs: InputOpener = readsDocument,
        on: EngineJobs = jobs,
    ): Outcome<Outputs> = played(request, inputs, on).outcome

    /** Le plan de [request], puis, s'il tient, son exécution, ses conséquences acceptées ; chaque étape a [timeoutMillis]. */
    protected fun played(
        request: RotatePages,
        inputs: InputOpener = readsDocument,
        on: EngineJobs = jobs,
        timeoutMillis: Long = TIMEOUT_MILLIS,
    ): Played {
        val started = SystemClock.elapsedRealtime()
        val plan = plan(request, inputs, on, timeoutMillis)
        val planned = SystemClock.elapsedRealtime()
        val events = if (plan is Outcome.Done) events(plan.value.acceptingAll(), inputs, on, timeoutMillis) else emptyList()
        val outcome = when (plan) {
            is Outcome.Done -> finished(events)
            is Outcome.Refused -> plan
            is Outcome.Failed -> plan
        }
        return Played(plan, events, outcome, planned - started, SystemClock.elapsedRealtime() - planned)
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

    /**
     * Exécute [plan] en arrière-plan, et rend la main quand il tourne dans `:probe`, dans l'outil ([isInTheTool]) : ses
     * événements, jusqu'à sa fin, ou jusqu'à ce que le test l'annule.
     */
    protected suspend fun runningInTheTool(
        plan: AcceptedPlan<Outputs>,
        on: EngineJobs = jobs,
    ): Deferred<List<JobEvent<Outputs>>> {
        val running = CompletableDeferred<Unit>()
        val collected = scope.async(Dispatchers.IO) {
            on.run(plan, readsDocument).onEach { if (it.isInTheTool()) running.complete(Unit) }.toList()
        }
        running.await()
        return collected
    }

    protected fun opener(file: File, mode: Int = ParcelFileDescriptor.MODE_READ_ONLY) = InputOpener { _, _ ->
        InputOpening.Opened(ParcelFileDescriptor.open(file, mode))
    }

    /** Un fournisseur sans fichier : chaque ouverture donne un tube neuf, que [feed] remplit de [bytes]. */
    protected fun pipeOf(bytes: ByteArray) = InputOpener { _, _ ->
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        feed(write, bytes)
        InputOpening.Opened(read)
    }

    /**
     * Écrit [bytes] dans [sink] sur un fil à part, comme un fournisseur, puis le ferme, avec [error] s'il en dit une.
     * Un moteur qui cesse de lire fait échouer l'écriture : seule compte alors la fin du tube.
     */
    protected fun feed(sink: ParcelFileDescriptor, bytes: ByteArray, error: String? = null) = thread {
        try {
            var written = 0
            while (written < bytes.size) written += Os.write(sink.fileDescriptor, bytes, written, bytes.size - written)
        } catch (expected: ErrnoException) {
            // Plus de lecteur.
        } catch (expected: InterruptedIOException) {
            // Idem.
        } finally {
            try {
                if (error == null) sink.close() else sink.closeWithError(error)
            } catch (expected: IOException) {
                // Le lecteur est parti avant la fin : rien à lui dire.
            }
        }
    }

    /** [opener], et le nombre de fois que le moteur le fait appeler. */
    protected fun counting(opener: InputOpener): Pair<AtomicInteger, InputOpener> {
        val asked = AtomicInteger()
        return asked to InputOpener { input, cancellation ->
            asked.incrementAndGet()
            opener.open(input, cancellation)
        }
    }

    protected fun fingerprintOf(bytes: ByteArray) =
        FileFingerprint(bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes).toHexString())

    protected fun directoryOf(workspace: WorkspaceRef) = workspace.directoryIn(context)

    protected fun contentsOf(workspace: WorkspaceRef): List<String> = directoryOf(workspace).list().orEmpty().toList()

    protected fun scratchOf(workspace: WorkspaceRef): List<String> =
        checkNotNull(File(directoryOf(workspace), Workspace.SCRATCH).list()) { "scratch/ absent" }.toList()

    /** La copie de l'entrée que le moteur a faite dans l'espace. */
    protected fun copyIn(workspace: WorkspaceRef) =
        File(directoryOf(workspace), "${Workspace.INPUT}/${InputCopy.NAME}")

    /** Le document que l'étape `run` écrit, qu'il existe ou non. */
    protected fun outputFileIn(workspace: WorkspaceRef) = File(directoryOf(workspace), "${Workspace.OUT}/$OUTPUT")

    /** Le document que l'étape `run` a écrit. */
    protected fun outputIn(workspace: WorkspaceRef): ByteArray = outputFileIn(workspace).readBytes()

    /** Les sorties de [workspace], finies ou en cours ; aucune si `out/` n'existe pas. */
    protected fun outputsIn(workspace: WorkspaceRef): List<String> =
        File(directoryOf(workspace), Workspace.OUT).list().orEmpty().toList()

    protected fun ranIn(workspace: WorkspaceRef): Boolean = File(directoryOf(workspace), ProbeTools.RAN).exists()

    /** Ce que la sonde a vu, une ligne par chose. */
    protected fun seenIn(workspace: WorkspaceRef): List<String> =
        File(directoryOf(workspace), ProbeTools.SEEN).readText().lines().filter(String::isNotEmpty)

    protected fun pidOf(suffix: String): Int? = processOf(suffix)?.pid

    /** Le processus [suffix] de l'appli, s'il vit, tel que le système le voit : son pid, son importance. */
    protected fun processOf(suffix: String): ActivityManager.RunningAppProcessInfo? =
        context.getSystemService(ActivityManager::class.java)
            .runningAppProcesses
            ?.firstOrNull { it.processName == context.packageName + suffix }

    /**
     * Un second client, dans `:orphan`, lance [probe] dans `:probe` ; une fois la tâche en cours, il est tué, et
     * [afterItsDeath] reçoit le pid de `:probe`.
     */
    protected fun orphanOf(probe: Probe, afterItsDeath: (probePid: Int) -> Unit) = orphanBy(
        Intent(context, OrphanService::class.java)
            .putExtra(OrphanService.PROBE, probe.name)
            .putExtra(OrphanService.WORKSPACE, workspaceOf(probe).name)
            .putExtra(OrphanService.INPUT, document.absolutePath),
        afterItsDeath,
    )

    /**
     * Un second client, dans `:orphan` ([OrphanService]), lancé par [orphan] : une fois qu'il tient `:probe` (sa marque),
     * il est tué, et [afterItsDeath] reçoit le pid de `:probe`.
     */
    protected fun orphanBy(orphan: Intent, afterItsDeath: (probePid: Int) -> Unit) {
        val marker = OrphanService.startedMarker(context).apply { delete() }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        check(context.bindService(orphan, connection, Context.BIND_AUTO_CREATE))
        try {
            assertThat(waitUntil(TIMEOUT_MILLIS) { marker.exists() }).isTrue()
            val probePid = checkNotNull(pidOf(PROBE))

            Process.killProcess(checkNotNull(pidOf(ORPHAN)))

            afterItsDeath(probePid)
        } finally {
            context.unbindService(connection)
        }
    }

    /** Arrête `:pdf`, qui a dépassé son délai, et attend sa mort : il ne travaille pas pendant le cas suivant. */
    protected fun stopEngine() {
        pidOf(PDF)?.let(Process::killProcess)
        check(waitUntil(Frontier.GRACE_MILLIS) { pidOf(PDF) == null }) { ":pdf survit à son arrêt" }
    }

    protected fun waitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val until = System.nanoTime() + timeoutMillis * 1_000_000
        while (System.nanoTime() < until) {
            if (condition()) return true
            Thread.sleep(POLL_MILLIS)
        }
        return condition()
    }

    /**
     * Le délai d'une demande sur [input], qui suit ce qu'elle coûte : 20 s, plus une seconde par Mio, plus une par
     * millier d'objets, comptés comme Pivoter les compte avant PdfBox ([ToolLimits.count]). L'analyse de PdfBox suit
     * les objets plus que la taille : mesuré sur le corpus réel (D-061, E2), un fichier de 21 Mio et 127 000 objets
     * demande, `check` puis `run`, de 54 s (API 26) à 96 s (API 34) dans cet APK de test, qui est debuggable. Un délai
     * de test, qui attrape un moteur bloqué ; les limites de production se mesurent sur une version non debuggable (E3).
     */
    protected fun timeoutFor(input: File): Long =
        TIMEOUT_MILLIS + input.length() / MIB * MILLIS_PER_MIB + objectsIn(input) * MILLIS_PER_THOUSAND_OBJECTS / THOUSAND

    private fun objectsIn(input: File): Long = FileInputStream(input).channel.use { channel ->
        Limits.ROTATE.count(ChannelBytes(channel, ChannelReads()) {}) {}.objects
    }

    companion object {
        const val PROBE = ":probe"
        const val ORPHAN = ":orphan"
        const val PDF = ":pdf"
        const val GRACE_MILLIS = 1_000L

        /** Une grâce qui n'expire pendant aucun test. */
        const val NEVER_MILLIS = 600_000L
        const val MARGIN_MILLIS = 1_000L
        const val WAITING_MILLIS = 300L

        /** Pour que `:probe`, arrêté, meure, et que le système le voie. */
        const val DEATH_MILLIS = 5_000L
        const val TIMEOUT_MILLIS = 20_000L
        const val POLL_MILLIS = 50L
        private const val MIB = 1024 * 1024
        private const val MILLIS_PER_MIB = 1_000L
        private const val MILLIS_PER_THOUSAND_OBJECTS = 1_000L
        private const val THOUSAND = 1_000L

        /** Le nom de la sortie d'un outil sur un document. */
        const val OUTPUT = "document.pdf"

        /** Ce que l'espace d'une tâche finie peut garder : la copie de l'entrée, `scratch/` vide, la sortie. */
        val LEFT_BY_A_TASK = setOf(
            Workspace.INPUT,
            "${Workspace.INPUT}/${InputCopy.NAME}",
            Workspace.SCRATCH,
            Workspace.OUT,
            "${Workspace.OUT}/$OUTPUT",
        )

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

/**
 * Une demande faite de bout en bout ([FrontierHarness.played]) : son plan, les événements de son exécution (aucun si le
 * plan ne tient pas), l'issue de sa dernière étape, la durée de chacune.
 */
internal class Played(
    val plan: Outcome<Plan<Outputs>>,
    val events: List<JobEvent<Outputs>>,
    val outcome: Outcome<Outputs>,
    val checkMillis: Long,
    val runMillis: Long,
) {
    /** Les termes du plan, s'il tient. */
    val terms: PlanTerms? get() = (plan as? Outcome.Done)?.value?.terms

    /** L'empreinte de l'entrée jugée, si le plan tient. */
    val fingerprint: FileFingerprint? get() = (plan as? Outcome.Done)?.value?.fingerprint
}

/** Ces octets commencent par [prefix] : un ajout incrémental commence par son entrée, octet pour octet. */
internal fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && copyOf(prefix.size).contentEquals(prefix)

/** Ce fichier commence par [prefix], lus l'un et l'autre en flux, par blocs. */
internal fun File.startsWith(prefix: File): Boolean = length() >= prefix.length() &&
    inputStream().use { content -> prefix.inputStream().use { expected -> content.beginsWith(expected) } }

/** [expected], lu jusqu'à sa fin, est le début de ce flux. */
private fun InputStream.beginsWith(expected: InputStream): Boolean {
    val wanted = ByteArray(BLOCK_BYTES)
    val read = ByteArray(BLOCK_BYTES)
    var count = expected.fill(wanted)
    var same = true
    while (same && count > 0) {
        same = fill(read, count) == count && (0 until count).all { wanted[it] == read[it] }
        count = expected.fill(wanted)
    }
    return same
}

/** Lit jusqu'à [length] octets dans [buffer], moins à la fin du flux seulement (`readNBytes` n'existe qu'à l'API 33). */
private fun InputStream.fill(buffer: ByteArray, length: Int = buffer.size): Int {
    var filled = 0
    while (filled < length) {
        val count = read(buffer, filled, length - filled)
        if (count < 0) break
        filled += count
    }
    return filled
}

private const val BLOCK_BYTES = 64 * 1024
