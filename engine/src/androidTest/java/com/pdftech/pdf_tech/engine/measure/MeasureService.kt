package com.pdftech.pdf_tech.engine.measure

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.storage.StorageManager
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Outputs
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Admission
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.DocumentTask
import com.pdftech.pdf_tech.engine.job.DocumentWork
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JudgedPlan
import com.pdftech.pdf_tech.engine.service.PivoterOracle
import com.pdftech.pdf_tech.engine.service.Tools
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Le service des mesures de la partie E (D-061, E3), dans son processus, `:measure` : il fait tourner la vraie
 * [DocumentTask] sur [Tools], avec les espaces de travail et la mémoire de production, sous un [MeasureScope].
 *
 * Une mesure par processus : la fiche écrite, il répond ; le test se délie, et le processus s'arrête. La mesure suivante
 * a donc un processus neuf, son JIT froid comme à la première tâche d'un `:pdf` qui démarre, son tas sans les restes du
 * document d'avant.
 */
internal class MeasureService : Service() {
    /** Les ressources de PdfBox-Android, comme `EngineService` les charge. */
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }

    override fun onBind(intent: Intent): IBinder = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            val request = MeasureRequest.of(message.data)
            val reply = message.replyTo
            thread(name = "mesure") {
                // La réponse part quoi qu'il arrive : sans fiche, le test le dit, au lieu d'attendre.
                try {
                    Measurement(this, request).write()
                } finally {
                    reply.send(Message.obtain())
                }
            }
            true
        },
    ).binder

    /** Le test a lu la fiche : le processus s'arrête. */
    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }
}

/** Une mesure : `check`, puis `run` si le plan tient, chacun sous son [MeasureScope] ; sa fiche, écrite en JSON. */
private class Measurement(private val context: Context, private val request: MeasureRequest) {
    private val root = Workspaces.rootIn(context)
    private val memory = MemoryProbe()

    /** Mesure, écrit la fiche, puis efface l'espace de travail, comme l'appli le purge. */
    fun write() {
        val workspace = WorkspaceRef("mesure-${UUID.randomUUID()}")
        val directory = File(root, workspace.name)
        check(directory.mkdirs()) { "espace de travail non créé" }
        try {
            val fiche = when (val ballast = Ballast.take(request.ballastMiB)) {
                null -> header().put(Fiche.BALLAST_REFUSED, true)
                else -> measure(workspace, directory).put(Fiche.BALLAST_BYTES, ballast.release())
            }
            request.fiche.parentFile?.mkdirs()
            request.fiche.writeText(fiche.toString(1))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun measure(ref: WorkspaceRef, directory: File): JSONObject {
        val workspace = Workspaces(root, AndroidDiskSpace(context.getSystemService(StorageManager::class.java)))
            .resolve(ref)
        val routed = Tools.route(request.case.request(ref))
        val work = DocumentWork(routed.request, routed.modification, MeasuringTool(routed.tool, memory), routed.limits)
        val fiche = header()
        val checked = stage(Stage.CHECK, workspace) { DocumentTask(work, it).check() }
        fiche.put(Stage.CHECK.name, checked.json)
        when (val outcome = checked.outcome) {
            null -> Unit
            is Outcome.Refused -> fiche.put(Fiche.ADMITTED, request.case.admits(outcome, null, null))
            is Outcome.Failed -> fiche.put(Fiche.ADMITTED, request.case.admits(outcome, null, null))
            is Outcome.Done -> run(outcome.value, work, workspace, directory, fiche)
        }
        // Après les étapes : la passe de plus ne chauffe pas le JIT de la mesure.
        return fiche.put("working", working(routed.limits))
    }

    /** `run` du plan [plan], dans la fiche : l'étape, et la sortie, son mode, l'issue jugée par l'oracle. */
    private fun run(plan: JudgedPlan, work: DocumentWork, workspace: Workspace, directory: File, fiche: JSONObject) {
        val ran = stage(Stage.RUN, workspace) {
            DocumentTask(work, it).run(plan.terms, plan.fingerprint, plan.terms.consequences)
        }
        fiche.put(Stage.RUN.name, ran.json)
        val output = (ran.outcome as? Outcome.Done<Outputs>)?.value?.files?.single()
            ?.let { File(directory, "${Workspace.OUT}/${it.name}") }
        val mode = output?.let { PivoterOracle.modeOf(it, request.input) }
        output?.let { fiche.put("output_bytes", it.length()).put("mode", mode) }
        ran.outcome?.let { fiche.put(Fiche.ADMITTED, request.case.admits(it, plan.terms, mode)) }
    }

    /** Ce qui fait la mesure : le cas, l'appareil, le tas, l'annulation demandée, les débuts des phases. */
    private fun header(): JSONObject = JSONObject()
        .put("case", request.case.id)
        .put("device", Build.MODEL)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("debuggable", context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        .put(Fiche.MAX_MEMORY, Runtime.getRuntime().maxMemory())
        .put(Fiche.BALLAST_MIB, request.ballastMiB)
        .put("input_bytes", request.input.length())
        .put("cancel", request.cancel?.let { JSONObject().put("stage", it.stage.name).put("phase", it.phase.name) })
        .put("starts", JSONObject().put(Stage.CHECK.name, starts(Stage.CHECK)).put(Stage.RUN.name, starts(Stage.RUN)))

    /**
     * Le plafond de la mémoire de travail du document, tel que la passe d'avant PdfBox le donne, et sa formule : le
     * script en retranche le terme des flux avant de calculer `k` et `c`. Sans plafond, un document refusé avant PdfBox.
     */
    private fun working(limits: ToolLimits): JSONObject {
        val admission = FileInputStream(request.input).channel.use { channel ->
            limits.admission(ChannelBytes(channel, ChannelReads()) {}) {}
        }
        return JSONObject()
            .put("per_input_byte", limits.working.perInputByte)
            .put("base_bytes", limits.working.baseBytes)
            .put("ceiling", (admission as? Admission.Admitted)?.working?.ceiling)
    }

    /**
     * [task] sous un scope neuf, échantillonné : l'issue, et l'étape en JSON. Une annulation, un manque de mémoire ou
     * une autre erreur s'y écrivent au lieu d'une issue : la fiche dit ce qui s'est passé, il n'y a pas d'issue à juger.
     */
    private fun <T> stage(stage: Stage, workspace: Workspace, task: (MeasureScope) -> Outcome<T>): Staged<T> {
        val cancelAt = request.cancel?.takeIf { it.stage == stage }?.value
        val scope = MeasureScope(workspace, request.input, cancelAt, memory)
        val sampler = Sampler(scope, memory).apply { start() }
        val outcome = runCatching { task(scope) }
        val end = System.nanoTime()
        sampler.finish()
        return Staged(outcome.getOrNull(), scope.toJson(end).put(Fiche.OUTCOME, describe(outcome)))
    }

    private class Staged<T>(val outcome: Outcome<T>?, val json: JSONObject)

    /**
     * Le lest (D-061, E3.3, précisions de conception, point 3) : des tableaux de 1 Mio, pour qu'un tas fragmenté ne
     * refuse pas un seul gros tableau, tenus pendant la mesure. [release] le rend après elle et avant la fiche, qui doit
     * s'écrire même après un manque de mémoire ; cet appel le garde atteignable jusque-là.
     */
    private class Ballast private constructor(private var blocks: List<ByteArray>?) {
        /** Rend le lest ; les octets tenus. */
        fun release(): Long = blocks.orEmpty().sumOf { it.size.toLong() }.also { blocks = null }

        companion object {
            private const val BLOCK_BYTES = 1 shl 20

            /** [mib] Mio de lest, ou `null` si le tas ne les laisse pas prendre. */
            fun take(mib: Int): Ballast? = try {
                Ballast(List(mib) { ByteArray(BLOCK_BYTES) })
            } catch (expected: OutOfMemoryError) {
                null
            }
        }
    }

    private companion object {
        fun starts(stage: Stage) =
            JSONArray(stage.starts().map { (phase, start) -> JSONObject().put("phase", phase.name).put("start", start) })

        fun describe(outcome: Result<Outcome<*>>): String = outcome.fold(
            onSuccess = { it.toString() },
            onFailure = { if (it is JobCancelledException) Fiche.CANCELLED else Fiche.error(it.javaClass) },
        )
    }
}
