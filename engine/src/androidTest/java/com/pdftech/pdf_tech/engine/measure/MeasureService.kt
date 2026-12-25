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
import com.pdftech.pdf_tech.engine.write.DiskSpace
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
 * Le service des mesures (D-061, E3 ; D-062, C.3.1), dans son processus, `:measure` : il fait tourner la vraie
 * [DocumentTask] sur [Tools], ou la vraie analyse d'une session ([AnalysisStep]), avec les espaces de travail de
 * production, sous un [MeasureScope].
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

/**
 * Une mesure : `check`, puis `run` si le plan tient, chacun sous son [MeasureScope], ou l'analyse d'une session ; sa
 * fiche, écrite en JSON.
 *
 * Le lest ne couvre que les étapes (D-061, E3.3) : la fiche se construit une fois qu'il est rendu, et ce qui la
 * remplit (le JSON, le mode de la sortie, la passe de la mémoire de travail) ne pèse pas sur l'essai.
 */
private class Measurement(private val context: Context, private val request: MeasureRequest) {
    private val root = WorkspaceRef.rootIn(context)
    private val memory = MemoryProbe()

    /** Mesure, écrit la fiche, puis efface l'espace de travail, comme l'appli le purge. */
    fun write() {
        val ref = WorkspaceRef("mesure-${UUID.randomUUID()}")
        val directory = File(root, ref.name)
        check(directory.mkdirs()) { "espace de travail non créé" }
        try {
            val workspace = Workspaces(root, DiskSpace.of(context), request.conditions.mainMemoryMiB * MIB).resolve(ref)
            val fiche = underBallast(stepsIn(ref, directory, workspace))
            request.fiche.parentFile?.mkdirs()
            request.fiche.writeText(fiche.toString(1))
        } finally {
            directory.deleteRecursively()
        }
    }

    /** Les étapes de la mesure, préparées dans [ref] : elles tournent sous le lest, et rendent ce qui remplit leur fiche. */
    private fun stepsIn(ref: WorkspaceRef, directory: File, workspace: Workspace): () -> (() -> JSONObject) =
        when (request.conditions.work) {
            MeasuredWork.TOOL -> toolSteps(ref, directory, workspace)
            MeasuredWork.ANALYSIS -> analysisStep(workspace)
        }

    /** La fiche de [steps], qui tournent sous le lest demandé, rendu avant qu'elle se remplisse. */
    private fun underBallast(steps: () -> (() -> JSONObject)): JSONObject {
        val ballast = Ballast.take(request.conditions.ballastMiB) ?: return header().put(Fiche.BALLAST_REFUSED, true)
        // Un manque de mémoire hors des tâches, dans la tenue de la mesure, est celui de l'essai.
        val fill = try {
            steps()
        } catch (expected: OutOfMemoryError) {
            null
        }
        val held = ballast.release()
        return (fill?.invoke() ?: header()).put(Fiche.MEASUREMENT_OUT_OF_MEMORY, fill == null).put(Fiche.BALLAST_BYTES, held)
    }

    /** L'étape de l'analyse d'une session (D-062, C.3.1). */
    private fun analysisStep(workspace: Workspace): () -> (() -> JSONObject) {
        val step = AnalysisStep(request, workspace, memory)
        return { step.run().let { ran -> { ran.into(header()) } } }
    }

    /** L'outil du cas, dans [ref], et ses étapes. */
    private fun toolSteps(ref: WorkspaceRef, directory: File, workspace: Workspace): () -> (() -> JSONObject) {
        val routed = Tools.ofThisProcess().route(request.case.request(ref))
        val work = DocumentWork(routed.request, routed.modification, MeasuringTool(routed.tool, memory), routed.limits)
        return { stages(work, workspace).let { stages -> { fiche(stages, directory, routed.limits) } } }
    }

    /** Sous le lest : `check`, puis `run` si le plan tient et que la demande va jusque-là ; rien d'autre. */
    private fun stages(work: DocumentWork, workspace: Workspace): Stages {
        val checked = stage(Stage.CHECK, workspace) { DocumentTask(work, it).check() }
        val ran = (checked.outcome as? Outcome.Done)?.value?.takeIf { request.conditions.lastStage == Stage.RUN }?.let { plan ->
            stage(Stage.RUN, workspace) {
                DocumentTask(work, it).run(plan.terms, plan.fingerprint, plan.terms.consequences)
            }
        }
        return Stages(checked, ran)
    }

    /**
     * La fiche de [stages], le lest rendu : chaque étape, l'empreinte du plan, puis la sortie, son mode, l'issue jugée
     * par l'oracle. Un plan sans `run` (E3.4) est jugé par ses termes, comme le serait son refus.
     */
    private fun fiche(stages: Stages, directory: File, limits: ToolLimits): JSONObject {
        val fiche = header().put(Stage.CHECK.name, stages.checked.json())
        when (val outcome = stages.checked.outcome) {
            null -> Unit
            is Outcome.Refused -> fiche.put(Fiche.ADMITTED, request.case.admits(outcome, null, null))
            is Outcome.Failed -> fiche.put(Fiche.ADMITTED, request.case.admits(outcome, null, null))
            is Outcome.Done -> {
                val plan = outcome.value
                fiche.put(Fiche.FINGERPRINT, "${plan.fingerprint.size} ${plan.fingerprint.sha256}")
                when (val ran = stages.ran) {
                    null -> fiche.put(Fiche.ADMITTED, request.case.plans(plan.terms))
                    else -> ran(ran, plan, directory, fiche)
                }
            }
        }
        // Après les étapes : la passe de plus ne chauffe pas le JIT de la mesure.
        return fiche.put("working", working(limits))
    }

    /** `run` du plan [plan], dans la fiche : l'étape, et la sortie, son mode, l'issue jugée par l'oracle. */
    private fun ran(ran: Staged<Outputs>, plan: JudgedPlan, directory: File, fiche: JSONObject) {
        fiche.put(Stage.RUN.name, ran.json())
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
        .put(Fiche.BALLAST_MIB, request.conditions.ballastMiB)
        .put(Fiche.DELIVERY, request.conditions.delivery.name)
        .put("last_stage", request.conditions.lastStage.name)
        .put("work", request.conditions.work.name)
        .put(Fiche.MAIN_MEMORY_MIB, request.conditions.mainMemoryMiB)
        .put("input_bytes", request.input.length())
        .put("cancel", request.conditions.cancel?.let { JSONObject().put("stage", it.stage.name).put("phase", it.phase.name) })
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
     * [task] sous un scope neuf, échantillonné : l'étape telle qu'elle a tourné. L'échantillonnage s'arrête et le
     * document de l'étape est oublié (`MemoryProbe.forget`) quoi qu'il arrive, manque de mémoire de la mesure compris.
     */
    private fun <T> stage(stage: Stage, workspace: Workspace, task: (MeasureScope) -> Outcome<T>): Staged<T> {
        val cancelAt = request.conditions.cancel?.takeIf { it.stage == stage }?.value
        val opens = { request.conditions.delivery.open(context, request.case.input, request.input) }
        val scope = MeasureScope(workspace, opens, cancelAt, memory)
        val sampler = Sampler(scope, memory).apply { start() }
        try {
            val result = runCatching { task(scope) }
            return Staged(result, scope, System.nanoTime())
        } finally {
            sampler.finish()
            memory.forget()
        }
    }

    /** Les étapes d'une mesure : `check`, et `run` si son plan a tenu. */
    private class Stages(val checked: Staged<JudgedPlan>, val ran: Staged<Outputs>?)

    /**
     * Une étape telle qu'elle a tourné, décrite en JSON par [json] une fois le lest rendu. Une annulation, un manque de
     * mémoire ou une autre erreur s'y écrivent au lieu d'une issue : la fiche dit ce qui s'est passé, il n'y a pas
     * d'issue à juger.
     */
    private class Staged<T>(private val result: Result<Outcome<T>>, private val scope: MeasureScope, private val end: Long) {
        val outcome: Outcome<T>? get() = result.getOrNull()

        fun json(): JSONObject = scope.toJson(end)
            .put(Fiche.OUTCOME, result.fold(onSuccess = { it.toString() }, onFailure = Fiche::stopped))
            .put(Fiche.TRACE, result.exceptionOrNull()?.takeUnless { it is JobCancelledException }?.let(::trace))

        /** Ce qu'a levé l'étape, et ses causes : chacune, son message et le haut de sa pile. */
        private fun trace(thrown: Throwable): JSONArray = JSONArray(
            generateSequence(thrown, Throwable::cause).take(MAX_CAUSES).flatMap { each ->
                sequenceOf("$each") + each.stackTrace.take(MAX_FRAMES).map { "  à $it" }
            }.toList(),
        )

        private companion object {
            const val MAX_CAUSES = 5
            const val MAX_FRAMES = 40
        }
    }

    /**
     * Le lest (D-061, E3.3, précisions de conception, point 3) : des tableaux de 1 Mio, pour qu'un tas fragmenté ne
     * refuse pas un seul gros tableau, tenus pendant les étapes. [release] le rend après elles et avant la fiche ; cet
     * appel le garde atteignable jusque-là.
     */
    private class Ballast private constructor(private var blocks: List<ByteArray>?) {
        /** Rend le lest ; les octets tenus. Sans rien allouer : il suit peut-être un manque de mémoire. */
        fun release(): Long {
            val held = (blocks?.size ?: 0) * BLOCK_BYTES.toLong()
            blocks = null
            return held
        }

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
        const val MIB = 1L shl 20

        fun starts(stage: Stage) =
            JSONArray(stage.starts().map { (phase, start) -> JSONObject().put("phase", phase.name).put("start", start) })
    }
}
