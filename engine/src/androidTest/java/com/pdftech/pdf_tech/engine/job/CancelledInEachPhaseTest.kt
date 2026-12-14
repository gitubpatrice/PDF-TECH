package com.pdftech.pdf_tech.engine.job

import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.TestLimits
import com.pdftech.pdf_tech.engine.service.AppFiles
import com.pdftech.pdf_tech.engine.service.FrontierHarness
import com.pdftech.pdf_tech.engine.service.PivoterOracle
import com.pdftech.pdf_tech.engine.service.ProofExport
import com.pdftech.pdf_tech.engine.service.Tools
import com.pdftech.pdf_tech.engine.write.AndroidDiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/**
 * L'annulation au cœur de chaque phase (D-061, E1, point 4 ; R-08). Par le service, une annulation à la première
 * progression d'une phase tombe après son travail : l'ouverture et les mesures ne donnent la leur qu'à leur fin. Ici,
 * la [DocumentTask] tourne dans le processus du test, sous un [JobScope] de test qui l'annule à un point d'annulation
 * choisi, sans aucun crochet dans le code de production.
 *
 * Chaque cas (les familles de `corpus/pivoter.json`, et un document au gros flux, enregistré par un ajout) est fait une
 * fois sans annulation, à chaque étape : ses points d'annulation sont rangés dans leurs phases ([Recording]). Puis il
 * est refait, annulé au premier point de chaque phase, au deuxième et à celui du milieu ; l'ouverture, le parcours des
 * pages et les mesures, l'empreinte d'un gros flux, l'écriture y passent. Chaque fois, la tâche sort par
 * [JobCancelledException], sur le chemin de la tâche enregistrée ; son espace de travail ne garde ni `.part`, ni
 * sortie, ni fichier de PdfBox ; aucun descripteur ne reste ouvert sur lui ni sur l'entrée ; rien n'a changé hors de
 * lui ; l'entrée reste intacte. Ce qui a été vu va dans `partie-e/coeur/`. Un refus des plafonds d'avant PdfBox, qui
 * n'ouvre jamais le document, ferme de même la copie de l'entrée.
 */
class CancelledInEachPhaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * Sans mémoire principale, comme les tests du ménage : chaque tampon de PdfBox est un fichier de `scratch/`, et
     * celui qu'une tâche annulée ne fermerait pas s'y voit, encore ouvert. En mémoire, il ne se verrait pas.
     */
    private val workspaces = Workspaces(
        Workspaces.rootIn(context),
        AndroidDiskSpace(context.getSystemService(StorageManager::class.java)),
        mainMemoryBytes = 0,
    )
    private val created = mutableListOf<File>()

    @Before
    fun setUp() = PDFBoxResourceLoader.init(context)

    @After
    fun tearDown() = created.forEach { it.deleteRecursively() }

    /** Le témoin de [openUnder] : il voit un fichier ouvert, même effacé depuis, et plus rien une fois fermé. */
    @Test
    fun theFilesThisProcessHoldsOpenAreSeen() {
        val directory = directoryOf(newWorkspace())
        val file = File(directory, "ouvert").apply { writeBytes(byteArrayOf(1)) }

        RandomAccessFile(file, "r").use {
            assertThat(openUnder(directory)).hasSize(1)
            file.delete()
            assertThat(openUnder(directory)).hasSize(1)
        }
        assertThat(openUnder(directory)).isEmpty()
    }

    /**
     * Un document que les plafonds d'avant PdfBox refusent n'est jamais ouvert : la tâche ferme quand même la copie de
     * son entrée, que seule l'ouverture fermait (vu resté ouvert, D-061).
     */
    @Test
    fun aDocumentRefusedBeforePdfBoxLeavesNothingOpen() {
        val case = PivoterOracle.families.getValue(SMALL)
        val input = Corpus.file(case.input)
        val ref = newWorkspace()
        val routed = Tools.route(case.request(ref))
        val work = DocumentWork(routed.request, routed.modification, routed.tool, TestLimits.tightened(objects = 1))

        val outcome = TaskScope(workspaces.resolve(ref), input, cancelAt = null).use { scope ->
            DocumentTask(work, scope).check().also {
                assertThat(openUnder(directoryOf(ref), input)).isEmpty()
            }
        }

        assertThat(outcome).isEqualTo(Outcome.Refused(listOf(Refusal.TooLarge(LimitKind.OBJECTS, 1))))
    }

    @Test
    fun eachCaseCancelledInTheHeartOfEachPhaseLeavesByTheCancellationAndLeavesNothingBehind() {
        val subjects = PivoterOracle.families.map { (family, case) ->
            Subject(family, Corpus.file(case.input), case.expected.getString("mode") == PivoterOracle.INCREMENTAL) {
                case.request(it)
            }
        } + bigStream()
        val recordings = subjects.flatMap { subject -> Stage.entries.map { stage -> recorded(subject, stage) } }
        val fiches = recordings.flatMap(::cancellations)
        val export = ProofExport.run(context, EXPORT)
        ProofExport.write(File(export, RECORDINGS), recordings.map(Recording::json))
        ProofExport.write(File(export, CANCELLATIONS), fiches.map(Fiche::json))

        val problems = fiches.flatMap { fiche -> fiche.problems.map { "${fiche.name} : $it" } } +
            subjects.filter { it.fingerprint() != it.fingerprintBefore }.map { "${it.name} : entrée modifiée" }
        assertWithMessage("problèmes :\n${problems.joinToString("\n")}").that(problems).isEmpty()
        // Chaque phase traversée a des points d'annulation, annulés en son cœur : sinon ce test passerait à vide.
        for (recording in recordings) {
            assertWithMessage(recording.name).that(recording.phases.keys)
                .containsExactlyElementsIn(recording.traverses).inOrder()
        }
        // Le gros flux s'annule au milieu de son empreinte, avant comme après la modification.
        val heart = fiches.filter { it.subject.name == BIG_STREAM && it.target.rank == MIDDLE }
            .filter { it.target.phase == Phase.BEFORE || it.target.phase == Phase.AFTER }
        assertThat(heart.map { it.where }).containsExactly(STREAM_FINGERPRINT, STREAM_FINGERPRINT)
    }

    /**
     * Les phases que traverse une tâche de [subject] à l'étape [stage] : l'exécution rouvre la copie que son plan a
     * faite, sans la refaire ; une réécriture complète ne prend aucune empreinte.
     */
    private fun traversedBy(subject: Subject, stage: Stage): List<Phase> = when (stage) {
        Stage.CHECK -> stage.phases
        Stage.RUN -> stage.phases - Phase.COPY - if (subject.incremental) emptySet() else setOf(Phase.BEFORE, Phase.AFTER)
    }

    /** [subject] à l'étape [stage], sans annulation : ses points d'annulation et ses progressions. */
    private fun recorded(subject: Subject, stage: Stage): Recording = attempt(subject, stage, cancelAt = null) {
        check(outcome is Outcome.Done) { "${subject.name}, $stage : $outcome" }
        Recording(subject, stage, traversedBy(subject, stage), scope.checkpoints, scope.reports.toList())
    }

    /** La tâche de [recording], refaite et annulée à chacun de ses points cibles, chaque fois jugée. */
    private fun cancellations(recording: Recording): List<Fiche> = recording.targets().map { target ->
        val fiche = Fiche(recording.subject, recording.stage, target)
        attempt(recording.subject, recording.stage, cancelAt = target.point) {
            fiche.where = scope.where
            if (outcome != null) fiche.problems += "sortie par son issue, $outcome, pas par l'annulation"
            val expected = recording.reports.filter { it.afterCheckpoints < target.point }
            if (scope.reports != expected) fiche.problems += "progression ${scope.reports}, enregistrée $expected"
            fiche.problems += AppFiles.inside(directory).filterNot(LEFT_BY_A_CANCELLED_TASK::contains)
                .map { "laissé dans l'espace de travail : $it" }
            fiche.problems += openUnder(directory, recording.subject.input).map { "encore ouvert : $it" }
            fiche.problems += AppFiles.of(context, excludedWith(directory)).changedSince(before)
                .map { "hors de son espace : $it" }
        }
        fiche
    }

    /**
     * [subject] à l'étape [stage], dans un espace neuf, annulé à son [cancelAt]-ième point d'annulation (jamais s'il
     * est nul) ; [judge] reçoit la tentative avant que le service de test ne ferme ce que la tâche aurait laissé ouvert.
     * L'exécution suit le plan de [subject], fait sans annulation dans le même espace, conséquences acceptées.
     */
    private fun <T> attempt(subject: Subject, stage: Stage, cancelAt: Int?, judge: Attempt.() -> T): T {
        val ref = newWorkspace()
        val directory = directoryOf(ref)
        try {
            val plan = if (stage == Stage.RUN) planned(subject, ref) else null
            val before = AppFiles.of(context, excludedWith(directory))
            return TaskScope(workspaces.resolve(ref), subject.input, cancelAt).use { scope ->
                val outcome = outcomeOf(DocumentTask(Tools.route(subject.request(ref)), scope), stage, plan)
                Attempt(scope, outcome, directory, before).judge()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    /** L'issue de [task] à l'étape [stage], qui suit [plan] à l'exécution ; nulle si elle est sortie par l'annulation. */
    private fun outcomeOf(task: DocumentTask, stage: Stage, plan: JudgedPlan?): Outcome<*>? = try {
        when (stage) {
            Stage.CHECK -> task.check()
            Stage.RUN -> with(checkNotNull(plan)) { task.run(terms, fingerprint, terms.consequences) }
        }
    } catch (expected: JobCancelledException) {
        null
    }

    /** Le plan de [subject] dans l'espace [ref], fait sans annulation. */
    private fun planned(subject: Subject, ref: WorkspaceRef): JudgedPlan =
        TaskScope(workspaces.resolve(ref), subject.input, cancelAt = null).use { scope ->
            val outcome = DocumentTask(Tools.route(subject.request(ref)), scope).check()
            checkNotNull((outcome as? Outcome.Done)?.value) { "${subject.name} : plan $outcome" }
        }

    /**
     * Une page « ajouts seulement » (`/SigFlags` 2) sans signature, que la garde enregistre par un ajout, et dont le
     * contenu, un flux de [BIG_STREAM_BYTES], s'empreint en soixante-quatre morceaux avant et après la modification.
     */
    private fun bigStream(): Subject {
        val content = STROKE.repeat(BIG_STREAM_BYTES / STROKE.length)
        val file = HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [] /SigFlags 2 >> >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>")
            .put(4, "<< /Length ${content.length} >>\nstream\n$content\nendstream")
            .write(File(Corpus.copies, "$BIG_STREAM.pdf"), HandWrittenPdf.Table.CLASSIC)
        created += file
        return Subject(BIG_STREAM, file, incremental = true) { RotatePages(InputRef(0), it, Rotation.QUARTER) }
    }

    /** Un espace de travail vide, comme l'appli le crée pour une demande. */
    private fun newWorkspace(): WorkspaceRef = WorkspaceRef("coeur-${UUID.randomUUID()}").also { ref ->
        val directory = directoryOf(ref)
        check(directory.mkdirs()) { "espace de travail non créé" }
        created += directory
    }

    private fun directoryOf(ref: WorkspaceRef) = File(Workspaces.rootIn(context), ref.name)

    /** Ce que les photographies des dossiers de l'appli laissent hors champ : ce qui est au test, et [workspace]. */
    private fun excludedWith(workspace: File) = listOf(Corpus.copies, ProofExport.root(context), workspace)

    /** Un cas : son nom, son entrée, s'il s'enregistre par un ajout, et sa demande dans un espace. */
    private class Subject(
        val name: String,
        val input: File,
        val incremental: Boolean,
        val request: (WorkspaceRef) -> RotatePages,
    ) {
        val fingerprintBefore = fingerprint()

        fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(input.readBytes()).toHexString()
    }

    /** Une progression : la valeur [done], rapportée après [afterCheckpoints] points d'annulation. */
    private data class Report(val afterCheckpoints: Int, val done: Int)

    /**
     * Le service d'une tâche faite dans ce processus : il ouvre l'entrée [input] en lecture seule, compte les points
     * d'annulation, et note chaque progression. À son [cancelAt]-ième point, il annule la tâche et le reste, comme
     * `RunningJob` ; il retient où, dans le moteur, l'annulation l'a atteinte. Sa fin ferme ce que la tâche aurait laissé
     * ouvert, comme le service.
     */
    private class TaskScope(
        override val workspace: Workspace,
        private val input: File,
        private val cancelAt: Int?,
    ) : JobScope, AutoCloseable {
        private val opened = mutableListOf<ParcelFileDescriptor>()
        private var cancelled = false
        val reports = mutableListOf<Report>()
        var checkpoints = 0
            private set
        var where: String? = null
            private set

        override fun checkpoint() {
            checkpoints++
            if (checkpoints == cancelAt) {
                cancelled = true
                where = whereInTheEngine()
            }
            if (cancelled) throw JobCancelledException()
        }

        override fun progress(done: Int, total: Int) {
            reports += Report(checkpoints, done)
        }

        override fun openInput(input: InputRef): ParcelFileDescriptor {
            checkpoint()
            return ParcelFileDescriptor.open(this.input, ParcelFileDescriptor.MODE_READ_ONLY).also { opened += it }
        }

        override fun close() = opened.forEach(ParcelFileDescriptor::close)

        /** La méthode du moteur qui a appelé ce point d'annulation, sans les relais qui le lui passent. */
        private fun whereInTheEngine(): String = Throwable().stackTrace.first { frame ->
            frame.className.startsWith(ENGINE) && !frame.className.startsWith(TaskScope::class.java.name) &&
                frame.methodName !in RELAYS && LAMBDA !in frame.className
        }.let { "${it.className.removePrefix(ENGINE)}.${it.methodName}" }
    }

    /** Une tâche faite : son service, son issue (nulle : sortie par l'annulation), son espace, l'appli d'avant elle. */
    private class Attempt(val scope: TaskScope, val outcome: Outcome<*>?, val directory: File, val before: AppFiles)

    /** Un point où annuler : le [rank] ([FIRST], [SECOND] ou [MIDDLE]) des [among] points de [phase]. */
    private class Target(val phase: Phase, val rank: String, val point: Int, val among: Int)

    /**
     * Une tâche de [subject] à l'étape [stage], qui [traverses] ces phases, faite sans annulation : ses [checkpoints]
     * points d'annulation, et ses progressions. Un point est à la phase dont la progression qui le suit rapporte le
     * travail ([Stage.phaseOf]) ; après la dernière, à la phase de celle-ci. Le dernier point d'une phase qui compte ses
     * octets (la copie, la relecture), qui lit la fin du fichier après sa dernière progression, est ainsi le premier de
     * la suivante : l'annuler éprouve leur frontière, et le premier de la phase elle-même est alors le deuxième (vu :
     * les plafonds d'avant PdfBox, à l'ouverture).
     */
    private class Recording(
        val subject: Subject,
        val stage: Stage,
        val traverses: List<Phase>,
        checkpoints: Int,
        val reports: List<Report>,
    ) {
        val name = "${subject.name}, ${stage.name.lowercase()}"
        val phases: Map<Phase, List<Int>> = (1..checkpoints).groupBy { point ->
            stage.phaseOf((reports.firstOrNull { it.afterCheckpoints >= point } ?: reports.last()).done, traverses)
        }

        /** Le premier point de chaque phase, le deuxième, et celui du milieu. */
        fun targets(): List<Target> = phases.flatMap { (phase, points) ->
            listOf(FIRST to 0, SECOND to 1, MIDDLE to points.size / 2)
                .mapNotNull { (rank, index) -> points.getOrNull(index)?.let { rank to it } }
                .distinctBy { it.second }
                .map { (rank, point) -> Target(phase, rank, point, points.size) }
        }

        fun json(): JSONObject = JSONObject()
            .put("subject", subject.name)
            .put("stage", stage.name)
            .put("phases", JSONObject(phases.entries.associate { (phase, points) -> phase.name to points.size }))
    }

    /** Une annulation : où, ce qu'elle a donné, ce qui ne va pas. */
    private class Fiche(val subject: Subject, val stage: Stage, val target: Target) {
        val name = "${subject.name}, ${stage.name.lowercase()}, ${target.phase.name.lowercase()}, ${target.rank}"
        val problems = mutableListOf<String>()
        var where: String? = null

        fun json(): JSONObject = JSONObject()
            .put("subject", subject.name)
            .put("stage", stage.name)
            .put("phase", target.phase.name)
            .put("rank", target.rank)
            .put("point", target.point)
            .put("among", target.among)
            .put("where", where ?: JSONObject.NULL)
            .put("problems", JSONArray(problems))
    }

    private companion object {
        const val EXPORT = "coeur"
        const val RECORDINGS = "phases.json"
        const val CANCELLATIONS = "annulations.json"
        const val FIRST = "premier"
        const val SECOND = "deuxième"
        const val MIDDLE = "milieu"

        const val BIG_STREAM = "gros-flux"

        /** La famille du petit document : refusé dès qu'il a plus d'un objet. */
        const val SMALL = "petit"

        /**
         * Soixante-quatre morceaux de l'empreinte d'un flux (`ChangeTracker`, 64 Kio chacun) : bien plus que les autres
         * points de sa phase, dont celui du milieu tombe ainsi dans sa lecture.
         */
        const val BIG_STREAM_BYTES = 4 * 1024 * 1024

        /** Un trait de la page : le contenu du gros flux le répète. */
        const val STROKE = "0 0 m 612 792 l S\n"

        /** Où l'empreinte d'un flux lit ses morceaux. */
        const val STREAM_FINGERPRINT = "write.CanonicalForm\$Encoder.content"

        const val ENGINE = "com.pdftech.pdf_tech.engine."

        /** Les relais d'un point d'annulation : les portées qui le passent, les références de fonction. */
        val RELAYS = setOf("checkpoint", "invoke")
        const val LAMBDA = "Lambda"

        /** Ce que l'espace d'une tâche annulée peut garder : la copie de l'entrée, `scratch/` et `out/` vides. */
        val LEFT_BY_A_CANCELLED_TASK = FrontierHarness.LEFT_BY_A_TASK - "${Workspace.OUT}/${FrontierHarness.OUTPUT}"

        /**
         * Les fichiers que ce processus tient ouverts sous [roots] (ou qui sont [roots]), effacés compris : ce que lit le
         * noyau dans `/proc/self/fd`. Un descripteur fermé entre la liste et sa lecture n'y est plus.
         */
        fun openUnder(vararg roots: File): List<String> {
            val prefixes = roots.map { it.canonicalPath }
            return File("/proc/self/fd").listFiles().orEmpty().mapNotNull { descriptor ->
                try {
                    Os.readlink(descriptor.path).removeSuffix(DELETED)
                } catch (expected: ErrnoException) {
                    null
                }
            }.filter { path -> prefixes.any { path == it || path.startsWith("$it/") } }
        }

        const val DELETED = " (deleted)"
    }
}
