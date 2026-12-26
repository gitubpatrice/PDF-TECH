package com.pdftech.pdf_tech.engine.service

import android.os.CancellationSignal
import android.os.SystemClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputFingerprint
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.job.Phase
import com.pdftech.pdf_tech.engine.job.Stage
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Les familles de Pivoter (D-061, E1, points 3 et 4 ; R-08) : un cas par genre de document (`families` de
 * `corpus/pivoter.json` : petit, gros, chiffré, signé, incrémental, complet), par le vrai service dans `:pdf`.
 *
 * - Par un tube, chacun finit comme par un fichier : même empreinte, mêmes termes, même issue, même mode, même sortie
 *   ([OracleCase.sameOutput]).
 * - Annulé dès son admission, puis à la première progression reçue dans chaque phase, au plan comme à l'exécution,
 *   chacun finit en `Cancelled` moins d'une seconde après l'annulation, ou sur son issue s'il a fini avant elle ;
 *   annulé dès son admission, son entrée retenue jusqu'à ce que `:pdf` ait reçu l'annulation, il finit en
 *   `Cancelled` sans rien écrire.
 *   `:pdf` reste le même, l'entrée intacte, l'espace de travail sans `.part`, rien n'est écrit hors de lui, et `out/`
 *   est vide ou porte la sortie entière, renommée avant l'annulation, que le `run` suivant efface (§6).
 *
 * L'annulation passe par le binder du service, sans `EngineJobs` : son client abandonne une collecte annulée sans en
 * attendre l'issue, la seule qui dise la latence. Ce qui a été vu va dans `partie-e/familles/`, pour E2.
 */
internal class PivoterFamiliesTest : FrontierHarness(EngineService::class.java) {
    private val production = engineJobs(Frontier.GRACE_MILLIS)
    private val ids = AtomicLong(RAW_IDS)

    @After
    fun closeProduction() = production.close()

    @Test
    fun throughAPipeEachVersionedFamilyEndsAsThroughAFile() = throughAPipe(CorpusPart.VERSIONED)

    @Test
    fun throughAPipeTheRealFamilyEndsAsThroughAFile() = throughAPipe(CorpusPart.REAL)

    @Test
    fun eachVersionedFamilyCancelledAtEachPhaseEndsWithinASecondAndLeavesNothingBehind() = cancelled(
        CorpusPart.VERSIONED,
    )

    @Test
    fun theRealFamilyCancelledAtEachPhaseEndsWithinASecondAndLeavesNothingBehind() = cancelled(CorpusPart.REAL)

    private fun throughAPipe(part: CorpusPart) {
        part.assumeOnTheDevice()
        val export = ProofExport.run(context, part.export(EXPORT))
        val fiches = PivoterOracle.families(part).map { (family, case) -> piped(family, case, File(export, family)) }
        ProofExport.write(File(export, PIPES), fiches.map(PipeFiche::json))

        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.family} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
    }

    private fun cancelled(part: CorpusPart) {
        part.assumeOnTheDevice()
        val families = PivoterOracle.families(part)
        val fiches = families.flatMap { (family, case) -> cancellations(family, case) }
        val export = ProofExport.run(context, part.export(EXPORT))
        ProofExport.write(File(export, CANCELLATIONS), fiches.map(CancelFiche::json))

        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.name} : $it" } }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        // Chaque famille, à chaque étape, a fini au moins une fois en `Cancelled` : sinon ce test passerait à vide.
        assertThat(fiches.filter { it.end == JobEnd.Cancelled }.map { it.family to it.stage }.toSet())
            .containsExactlyElementsIn(families.keys.flatMap { family -> Stage.entries.map { family to it } })
    }

    /** [case] par un fichier, puis par un tube des mêmes octets ; leurs sorties exportées dans [export]. */
    private fun piped(family: String, case: OracleCase, export: File): PipeFiche {
        val fiche = PipeFiche(family, case)
        val input = Corpus.file(case.input)
        val bytes = input.readBytes()
        val timeout = timeoutFor(input)
        try {
            val byFile = through(case, opener(input), timeout)
            val byPipe = through(case, pipeOf(bytes), timeout)
            fiche.judge(byFile, byPipe, fingerprintOf(bytes))
            export.mkdirs()
            byFile.output?.let { File(export, BY_FILE).writeBytes(it) }
            byPipe.output?.let { File(export, BY_PIPE).writeBytes(it) }
        } catch (late: TimeoutCancellationException) {
            fiche.problems += "délai de $timeout ms dépassé (${late.message})"
            stopEngine()
        }
        return fiche
    }

    /**
     * [case] de bout en bout par [inputs], dans un espace neuf : ce qu'il a donné, et sa sortie s'il en a une, avec son
     * mode.
     */
    private fun through(case: OracleCase, inputs: InputOpener, timeout: Long): Through {
        val workspace = newWorkspace()
        val played = played(case.request(workspace), inputs, production, timeout)
        val output = outputFileIn(workspace).takeIf(File::exists)?.readBytes()
        return Through(played, output, output?.let { PivoterOracle.modeOf(it, Corpus.file(case.input).readBytes()) })
    }

    /** [case] annulé dès son admission, puis dans chaque phase, au plan puis à l'exécution ; chaque fois jugé. */
    private fun cancellations(family: String, case: OracleCase): List<CancelFiche> {
        val input = Corpus.file(case.input)
        val timeout = timeoutFor(input)
        val reference = through(case, opener(input), timeout)
        check(case.admits(reference.played.outcome, reference.played.terms, reference.mode)) {
            "$family : la référence finit sur ${reference.played.outcome}"
        }
        val fingerprint = fingerprintOf(input.readBytes())
        return Stage.entries.flatMap { stage ->
            (listOf(null) + stage.phases).map { phase ->
                CancelFiche(family, case, stage, phase).also { cancelled(it, input, reference, fingerprint, timeout) }
            }
        }
    }

    /** La tâche de [fiche], lancée dans un espace neuf, annulée où la fiche le dit, puis jugée. */
    private fun cancelled(
        fiche: CancelFiche,
        input: File,
        reference: Through,
        fingerprint: InputFingerprint,
        timeout: Long,
    ) {
        val workspace = newWorkspace()
        val inputs = opener(input)
        val request = fiche.case.request(workspace)
        try {
            val stage = when (fiche.stage) {
                Stage.CHECK -> JobStage.Check
                // Le plan d'abord, dans le même espace : `run` y relit la copie que le plan a jugée. Annulée dès son
                // admission, la tâche doit au contraire demander son entrée ([rawJob]) : son plan se fait ailleurs.
                Stage.RUN -> {
                    val planned = if (fiche.phase == null) fiche.case.request(newWorkspace()) else request
                    val plan = plan(planned, inputs, production, timeout)
                    val accepted = checkNotNull((plan as? Outcome.Done)?.value) { "plan : $plan" }.acceptingAll()
                    JobStage.Run(accepted.seen, accepted.fingerprint, accepted.consented)
                }
            }
            val before = AppFiles.beside(context, directoryOf(workspace))
            val job = rawJob(request, stage, inputs, fiche.phase?.let(fiche.stage::startOf), timeout)
            fiche.judge(job, outputFileIn(workspace).takeIf(File::exists)?.readBytes(), reference, fingerprint)
            if (job.end == null) stopEngine()
            fiche.problems += AppFiles.inside(directoryOf(workspace)).filterNot(LEFT_BY_A_TASK::contains)
                .map { "laissé dans l'espace de travail : $it" }
            fiche.problems += AppFiles.beside(context, directoryOf(workspace)).changedSince(before)
                .map { "hors de son espace : $it" }
            if (job.pid != pidOf(PDF)) fiche.problems += ":pdf a changé : ${job.pid}, puis ${pidOf(PDF)}"
        } catch (late: TimeoutCancellationException) {
            fiche.problems += "plan au-delà de $timeout ms (${late.message})"
            stopEngine()
        }
        if (fingerprintOf(input.readBytes()) != fingerprint) fiche.problems += "entrée modifiée"
    }

    /**
     * [request] à l'étape [stage], par le binder du service : annulée dès son admission si [threshold] est nul
     * ([cancelAtAdmission]), sinon à la première progression qui le dépasse. Ce qu'elle a donné, et quand ; sans issue
     * après [timeout], elle est laissée à [stopEngine].
     */
    private fun rawJob(request: RotatePages, stage: JobStage, inputs: InputOpener, threshold: Int?, timeout: Long): RawJob {
        val envelope = JobRequest(ids.incrementAndGet(), request, stage)
        val job = RawJob()
        val held = if (threshold == null) HeldInput(inputs, timeout) else null
        EngineConnection(context, service).use { link ->
            val engine = checkNotNull(runBlocking { link.ready() }) { ":pdf n'a pas démarré" }
            job.pid = pidOf(PDF)
            val listener = JobListener(
                onProgress = { done, _ ->
                    if (threshold != null && done > threshold && job.cancelling(done)) link.cancel(envelope.id)
                },
                onFinished = job::ended,
            )
            // Comme `EngineJobs` : `:pdf` arrêté finit la tâche aussitôt.
            val stopped = link.whenStopped { listener.end(JobEnd.Failed(Failure.EngineStopped)) }
            InputSource(request.inputs, held ?: inputs).use { source ->
                engine.start(envelope, source, listener)
                held?.let { cancelAtAdmission(link, engine, envelope, job, it) }
                job.await(timeout)
            }
            stopped.dispose()
        }
        return job
    }

    /**
     * Annule la tâche [envelope], admise, pendant qu'elle attend son entrée [held], et ne la lui donne qu'une fois
     * l'annulation reçue par `:pdf` (D-061, correctif d'E1). `cancel` ne répond pas, mais le Binder livre un à un, dans
     * leur ordre, les appels `oneway` faits au service : un témoin, qui attend la voie derrière la tâche retenue, annulé
     * après elle, finit en `Cancelled` quand l'annulation de la tâche a été reçue. Chaque attente cède aussi à la fin de
     * la tâche ; l'entrée est rendue sur tout chemin.
     */
    private fun cancelAtAdmission(
        link: EngineConnection,
        engine: IEngineService,
        envelope: JobRequest,
        job: RawJob,
        held: HeldInput,
    ) {
        try {
            if (!waitUntil(held.timeoutMillis) { held.asked || job.end != null } || !held.asked) return
            val witness = RawJob()
            val witnessed = JobRequest(ids.incrementAndGet(), envelope.request, JobStage.Check)
            InputSource(envelope.request.inputs, REFUSES_ALL).use { refused ->
                engine.start(witnessed, refused, JobListener(onProgress = { _, _ -> }, onFinished = witness::ended))
                if (job.cancelling(null)) link.cancel(envelope.id)
                link.cancel(witnessed.id)
                waitUntil(held.timeoutMillis) { witness.end != null || job.end != null }
            }
        } finally {
            held.release()
        }
    }

    /**
     * L'entrée d'une tâche annulée dès son admission : la tâche la demande à [opener] après son premier point
     * d'annulation, avant toute copie, puis l'attend jusqu'à [release], au plus [timeoutMillis].
     */
    private class HeldInput(private val opener: InputOpener, val timeoutMillis: Long) : InputOpener {
        private val released = CountDownLatch(1)

        @Volatile
        var asked = false
            private set

        override fun open(input: InputRef, cancellation: CancellationSignal): InputOpening {
            asked = true
            released.await(timeoutMillis, TimeUnit.MILLISECONDS)
            return opener.open(input, cancellation)
        }

        fun release() = released.countDown()
    }

    /** Une demande faite de bout en bout, et sa sortie, s'il en reste une. */
    private class Through(val played: Played, val output: ByteArray?, val mode: String?)

    /** Ce qu'une tâche lancée par le binder a donné : son issue, l'heure de son annulation et celle de sa fin. */
    private class RawJob {
        private val over = CountDownLatch(1)
        private val cancelled = AtomicBoolean(false)

        @Volatile
        private var cancelledAt = 0L

        @Volatile
        private var endedAt = 0L

        var pid: Int? = null

        /** La progression reçue quand la tâche a été annulée ; nulle si elle l'a été dès son admission. */
        @Volatile
        var cancelledOn: Int? = null
            private set

        @Volatile
        var end: JobEnd? = null
            private set

        /** De l'annulation à l'issue ; nulle sans annulation, ou si l'issue l'a devancée. */
        val latencyMillis: Long?
            get() = (endedAt - cancelledAt).takeIf { cancelled.get() && end != null && it >= 0 }

        /** Vrai la première fois seulement : la tâche s'annule une fois, à la progression [done]. */
        fun cancelling(done: Int?): Boolean {
            if (!cancelled.compareAndSet(false, true)) return false
            cancelledOn = done
            cancelledAt = SystemClock.elapsedRealtime()
            return true
        }

        fun ended(end: JobEnd) {
            endedAt = SystemClock.elapsedRealtime()
            this.end = end
            over.countDown()
        }

        fun await(timeoutMillis: Long) = over.await(timeoutMillis, TimeUnit.MILLISECONDS)
    }

    /** Une famille par un fichier et par un tube : ce qui les sépare. */
    private class PipeFiche(val family: String, private val case: OracleCase) {
        val problems = mutableListOf<String>()
        private var sizes = emptyList<Int?>()

        fun judge(byFile: Through, byPipe: Through, fingerprint: InputFingerprint) {
            sizes = listOf(byFile.output?.size, byPipe.output?.size)
            if (!case.admits(byFile.played.outcome, byFile.played.terms, byFile.mode)) {
                problems += "par le fichier : ${byFile.played.outcome}, mode ${byFile.mode} ; attendue : ${case.expected}"
            }
            for ((way, through) in listOf(BY_FILE to byFile, BY_PIPE to byPipe)) {
                if (through.played.fingerprint != fingerprint) problems += "$way : empreinte ${through.played.fingerprint}"
            }
            if (byPipe.played.terms != byFile.played.terms) problems += "termes ${byPipe.played.terms}"
            if (byPipe.played.outcome != byFile.played.outcome) problems += "issue ${byPipe.played.outcome}"
            if (byPipe.mode != byFile.mode) problems += "mode ${byPipe.mode}"
            val (file, pipe) = byFile.output to byPipe.output
            if (file == null || pipe == null || !case.sameOutput(file, pipe)) problems += "sorties différentes : $sizes"
        }

        fun json(): JSONObject = JSONObject()
            .put("family", family)
            .put("id", case.id)
            .put("sizes", JSONArray(sizes))
            .put("problems", JSONArray(problems))
    }

    /** Une annulation : où, ce qu'elle a donné, et ce qui ne va pas. */
    private class CancelFiche(val family: String, val case: OracleCase, val stage: Stage, val phase: Phase?) {
        val name = "$family, ${stage.name.lowercase()}, ${phase?.name?.lowercase() ?: "admission"}"
        val problems = mutableListOf<String>()
        var end: JobEnd? = null
            private set
        private var cancelledOn: Int? = null
        private var latencyMillis: Long? = null
        private var outputSize: Int? = null

        /**
         * [job], laissant [output] : `Cancelled` sous la seconde, ou, finie avant l'annulation, l'issue de [reference] ;
         * aucune sortie après un plan, et après une exécution aucune ou toute celle de [reference]. Annulée dès son
         * admission, la tâche ne fait rien : `:pdf` a reçu l'annulation avant qu'elle ait son entrée ([rawJob]). Un
         * point d'annulation muet la laisserait copier celle-ci, puis écrire et renommer toute sa sortie.
         */
        fun judge(job: RawJob, output: ByteArray?, reference: Through, fingerprint: InputFingerprint) {
            end = job.end
            cancelledOn = job.cancelledOn
            latencyMillis = job.latencyMillis
            outputSize = output?.size
            val result = job.end
            if (result == null) problems += "aucune issue" else judgeEnd(result, job.latencyMillis, reference, fingerprint)
            if (output != null) judgeOutput(output, reference.output)
            if (result is JobEnd.Done && output == null) problems += "Done sans sortie"
            if (phase == null && (result != JobEnd.Cancelled || output != null)) {
                problems += "annulée dès son admission : $result, sortie de ${output?.size} octets"
            }
        }

        /**
         * `Cancelled`, ou l'issue de [reference] : la tâche a fini avant que l'annulation l'atteigne. L'une comme
         * l'autre arrive moins d'une seconde après l'annulation : une tâche qui l'ignore et finit plus tard n'est pas
         * « finie avant ».
         */
        private fun judgeEnd(result: JobEnd, latency: Long?, reference: Through, fingerprint: InputFingerprint) {
            val finished = when (stage) {
                Stage.CHECK -> JobEnd.Planned(checkNotNull(reference.played.terms), fingerprint)
                Stage.RUN -> (reference.played.outcome as? Outcome.Done)?.let { JobEnd.Done(it.value) }
            }
            if (result == JobEnd.Cancelled && latency == null) problems += "Cancelled sans annulation avant"
            if (result != JobEnd.Cancelled && result != finished) problems += "issue $result, attendue $finished"
            if (latency != null && latency > LATENCY_MILLIS) problems += "$result $latency ms après l'annulation"
        }

        /** Aucune sortie après un plan ; après une exécution, toute celle de la référence ([expected]). */
        private fun judgeOutput(output: ByteArray, expected: ByteArray?) {
            when {
                stage == Stage.CHECK -> problems += "une sortie après un plan"
                expected == null || !case.sameOutput(output, expected) ->
                    problems += "sortie de ${output.size} octets, autre que la référence (${expected?.size})"
            }
        }

        fun json(): JSONObject = JSONObject()
            .put("family", family)
            .put("id", case.id)
            .put("stage", stage.name)
            .put("phase", phase?.name ?: JSONObject.NULL)
            .put("cancelled_on", cancelledOn ?: JSONObject.NULL)
            .put("end", end?.toString() ?: JSONObject.NULL)
            .put("latency_ms", latencyMillis ?: JSONObject.NULL)
            .put("output_bytes", outputSize ?: JSONObject.NULL)
            .put("problems", JSONArray(problems))
    }

    private companion object {
        const val EXPORT = "familles"
        const val PIPES = "tubes.json"
        const val CANCELLATIONS = "annulations.json"
        const val BY_FILE = "fichier.pdf"
        const val BY_PIPE = "tube.pdf"

        /** Les identifiants des tâches lancées par le binder, loin de ceux de `EngineJobs` : `:pdf` les tient uniques. */
        const val RAW_IDS = 1_000_000_000L

        /** De l'annulation à l'issue, au plus (R-08). */
        const val LATENCY_MILLIS = 1_000L

        /** La source du témoin d'une annulation dès l'admission : il ne tourne jamais, et n'aurait rien à lire. */
        val REFUSES_ALL = InputOpener { _, _ -> InputOpening.Unavailable(InputProblem.ACCESS_LOST) }
    }
}
