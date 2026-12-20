package com.pdftech.pdf_tech.engine.service

import android.graphics.Bitmap
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobListener
import com.pdftech.pdf_tech.engine.client.JobRequest
import com.pdftech.pdf_tech.engine.client.JobStage
import com.pdftech.pdf_tech.engine.contract.AcceptedPlan
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.HiddenRevisions
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Les chiffrés des sessions (D-062, B.5.2) : la sonde de chiffrement et le choix du rendu (points 1 et 2), ce que
 * chaque chiffré ouvre et par où ; la place de la sonde en tête de la voie « outil » (point 4), et son annulation
 * (point 5), en file, en cours, ou jamais lue ; son tas épuisé, celui qu'une tâche d'outil épuise pendant qu'elle
 * attend, et ce qu'elle laisse à PdfBox ([ProbeEncryption]).
 * Les refus de la sonde, qui ne vont jamais à PdfRenderer, sont dans [SessionTest].
 */
internal class SessionEncryptionTest : SessionHarness() {
    /**
     * Un chiffré « propriétaire seul » s'ouvre sans mot de passe, quel que soit celui donné (il ne sert qu'à l'analyse),
     * et se rend comme PdfRenderer le dessine.
     */
    @Test
    fun aFileThatOpensWithTheEmptyUserPasswordRendersWhicheverPasswordIsGiven() {
        val file = Corpus.file(OWNER_ONLY)
        val (_, owner) = passwordsOf(OWNER_ONLY)

        for (password in listOf(null, Password(WRONG_PASSWORD), owner)) {
            val session = open(file, password = password)
            assertThat(session.hidesRevisions).isFalse()
            assertRendersAsPdfRenderer(session, file = file)
            closed(session)
        }
    }

    /**
     * Un chiffré qui exige un mot de passe s'ouvre avec le sien, utilisateur ou propriétaire, sous un propriétaire vide
     * aussi : à partir d'Android 15, l'original, le mot de passe passé à PdfRenderer (`LoadParams`, point 7). Avant,
     * refusé sans aller à PdfRenderer, jusqu'à la copie de B.5.3 : une session ouverte rend toujours, dans le même
     * `:probe`.
     */
    @Test
    fun aFileThatNeedsAPasswordOpensWithItsOwnFromAndroid15() {
        val witness = open()
        val probePid = checkNotNull(pidOf(PROBE))

        for (name in listOf(ENCRYPTED, EMPTY_OWNER)) {
            val file = Corpus.file(name)
            for (password in passwordsOf(name).toList().filter { it.text.isNotEmpty() }) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val session = open(file, password = password)
                    val rendered = render(session, 0, FRAME) as Rendering.Rendered
                    assertWithMessage(name).that(rendered.image.sameAs(referenceWith(file, password))).isTrue()
                    closed(session)
                } else {
                    assertWithMessage(name).that(openOutcome(opener(file), password = password))
                        .isEqualTo(Outcome.Refused(listOf(Refusal.PasswordRequired)))
                }
            }
        }

        assertRendersAsPdfRenderer(witness, frame = COLLECTING)
        assertThat(pidOf(PROBE)).isEqualTo(probePid)
    }

    /**
     * Un mot de passe vide n'en est pas un : sous un propriétaire vide, il n'ouvre rien, comme PdfRenderer sans mot de
     * passe, où PdfBox l'aurait essayé en propriétaire.
     */
    @Test
    fun anEmptyPasswordIsNoPassword() {
        assertThat(openOutcome(opener(Corpus.file(EMPTY_OWNER)), password = Password("")))
            .isEqualTo(Outcome.Refused(listOf(Refusal.PasswordRequired)))
    }

    /**
     * Une sonde dont la lecture échoue ne conclut rien ([ProbeEncryption.FAILING]) : PdfRenderer en juge, et, là où il
     * cache une révision (Android 11 à 14 ici), la session ne dit pas qu'il n'en cache aucune. À partir d'Android 15,
     * il reçoit le mot de passe donné, celui de la sonde, qui n'ouvre pas ce fichier : il le refuse.
     */
    @Test
    fun aProbeThatFailsToReadConcludesNothing() {
        val file = Corpus.file(OWNER_ONLY)
        val opening = openOutcome(opener(file), password = ProbeEncryption.FAILING)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            assertThat(opening).isEqualTo(Outcome.Refused(listOf(Refusal.WrongPassword)))
        } else {
            val session = (opening as Outcome.Done).value
            assertThat(session.hidesRevisions).isEqualTo(Build.VERSION.SDK_INT in HiddenRevisions.AFFECTED_APIS)
            assertRendersAsPdfRenderer(session, file = file)
        }
    }

    /**
     * Ce que la sonde a laissé à PdfBox s'oublie à sa fin, comme d'une tâche d'outil (D-060, F4) : la session ouverte,
     * la table des noms de PdfBox ne garde plus celui que la sonde a lu ([ProbeEncryption.NAMING]). Servie dans ce
     * processus, pour lire cette table entre la sonde et la suite : une tâche d'outil l'oublierait elle-même.
     */
    @Test
    fun theNamesReadByAProbeDoNotOutliveIt() {
        val listener = HeldListener()
        val rules = rulesInThisProcess(prober = ProbeEncryption)
        val request = rawRequest(password = ProbeEncryption.NAMING)
        val session = servedInThisProcess(listener, request, opener(Corpus.file(OWNER_ONLY)), rules)
        awaited(listener.opened)

        assertThat(whetherPdfBoxKeeps(LEFT_NAME)).isEqualTo("oublié")
        session.close()
        awaited(listener.released)
    }

    /**
     * La sonde passe avant les tâches d'outil en file, jamais avant celle qui tourne (point 4) : derrière A, qui tourne,
     * et B, en file, l'ouverture d'un chiffré attend A seule ; A annulée, la session s'ouvre pendant que B tourne.
     */
    @Test
    fun aProbeGoesBeforeTheToolJobsWaitingButAfterTheOneRunning() {
        val (a, b) = List(2) { accepted(request(Probe.PATIENT)) }
        val running = runBlocking { withTimeout(TIMEOUT_MILLIS) { runningInTheTool(a) } }
        val waiting = scope.async(Dispatchers.IO) { jobs.run(b, readsDocument).toList() }
        Thread.sleep(WAITING_MILLIS)
        val opening = scope.async(Dispatchers.IO) { openOutcome(opener(Corpus.file(OWNER_ONLY))) }

        Thread.sleep(MARGIN_MILLIS)
        assertThat(opening.isCompleted).isFalse()
        running.cancel()

        assertThat(awaited(opening)).isInstanceOf(Outcome.Done::class.java)
        assertThat(waiting.isCompleted).isFalse()
        waiting.cancel()
    }

    /**
     * Le tas épuisé dans la sonde épuise `:probe` : derrière A, qui tourne, la sonde passe avant B, en file ; A annulée,
     * la sonde manque de mémoire ([ProbeEncryption.STARVED]), et B finit sans avoir tourné, comme derrière une tâche
     * d'outil épuisée. Sur une sonde patiente, par son binder seul : aucun client n'arrête `:probe` à la fin de la
     * sonde, et B ne finit que par la voie. Le fil de la session épuise aussi le processus, après la sonde : que la
     * voie ne reprenne qu'épuisée, sans course avec lui, [aStarvedSessionTaskExhaustsTheProcessBeforeTheLaneGoesOn]
     * l'éprouve.
     */
    @Test
    fun aProbeThatRunsOutOfMemoryLetsNoToolJobWaitingBehindItStart() = onAPatientProbe { engine, patient ->
        val queuedWorkspace = workspaceOf(Probe.DONE)
        val queued = accepted(Probe.DONE.request(queuedWorkspace), patient)
        val running = accepted(request(Probe.PATIENT), patient)

        RawJob(engine, running, RUNNING_JOB_ID).use { a ->
            awaited(a.inTheTool)
            RawJob(engine, queued, QUEUED_JOB_ID).use { b ->
                Thread.sleep(WAITING_MILLIS)
                openingRaw(engine, ProbeEncryption.STARVED) { opening ->
                    Thread.sleep(MARGIN_MILLIS)

                    engine.cancel(RUNNING_JOB_ID)

                    assertThat(awaited(opening.notOpened).end).isEqualTo(JobEnd.Failed(Failure.OutOfMemory))
                    assertThat(awaited(b.end)).isEqualTo(JobEnd.Failed(Failure.EngineStopped))
                    assertThat(ranIn(queuedWorkspace)).isFalse()
                }
            }
        }
    }

    /**
     * Un travail de session qui manque de mémoire épuise le processus sur le fil de la voie, avant qu'elle reprenne la
     * tâche suivante ([Probe.STARVES_A_SESSION_TASK]). Aucun fil de session ne l'attend, qui l'épuiserait à son tour :
     * aucune course ne cache un travail qui laisserait la voie reprendre.
     */
    @Test
    fun aStarvedSessionTaskExhaustsTheProcessBeforeTheLaneGoesOn() {
        val workspace = workspaceOf(Probe.STARVES_A_SESSION_TASK)
        val seen = File(directoryOf(workspace), ProbeTools.SEEN)

        try {
            assertThat(outcome(Probe.STARVES_A_SESSION_TASK.request(workspace))).isInstanceOf(Outcome.Done::class.java)
            assertThat(waitUntil(TIMEOUT_MILLIS) { seen.length() > 0 }).isTrue()
            assertThat(seenIn(workspace)).containsExactly("épuisé")
        } finally {
            // Épuisé, `:probe` ne commence plus rien, et personne ne l'arrête : le test suivant en trouve un neuf.
            pidOf(PROBE)?.let(::stopped)
        }
    }

    /**
     * Une sonde en tête de la voie ne tourne pas dans un processus qu'une tâche d'outil vient d'épuiser : derrière A,
     * qui tourne, la sonde attend ; A annulée manque de mémoire ([Probe.OOM_WHEN_CANCELLED]), et l'ouverture finit
     * comme si `:probe` était déjà arrêté, sans erreur du moteur (D-061, E4). Sur une sonde patiente, par son binder
     * seul, comme le test précédent.
     */
    @Test
    fun aProbeWaitingWhileAToolJobRunsOutOfMemoryNeverRuns() = onAPatientProbe { engine, patient ->
        RawJob(engine, accepted(request(Probe.OOM_WHEN_CANCELLED), patient), RUNNING_JOB_ID).use { a ->
            awaited(a.inTheTool)
            openingRaw(engine, password = null) { opening ->
                Thread.sleep(MARGIN_MILLIS)

                engine.cancel(RUNNING_JOB_ID)

                assertThat(awaited(a.end)).isEqualTo(JobEnd.Failed(Failure.OutOfMemory))
                assertThat(awaited(opening.notOpened).end).isEqualTo(JobEnd.Failed(Failure.EngineStopped))
            }
        }
    }

    /**
     * Une ouverture annulée pendant que sa sonde attend la voie finit aussitôt (point 5) : la sonde finit sans tourner,
     * le chien de garde n'arrête pas `:probe`, et la tâche qui tourne ne s'en ressent pas.
     */
    @Test
    fun anOpeningCancelledWhileItsProbeWaitsEndsAtOnce() {
        val running = runBlocking { withTimeout(TIMEOUT_MILLIS) { runningInTheTool(accepted(request(Probe.PATIENT))) } }
        val probePid = checkNotNull(pidOf(PROBE))
        val opening = scope.launch { openingOf(OWNER_ONLY, null, newWorkspace()) }
        Thread.sleep(MARGIN_MILLIS)

        runBlocking { opening.cancelAndJoin() }
        Thread.sleep(GRACE_MILLIS + DEATH_MILLIS)

        assertThat(pidOf(PROBE)).isEqualTo(probePid)
        assertThat(running.isCompleted).isFalse()
        running.cancel()
    }

    /**
     * Une annulation venue juste avant que la sonde soit en file, que [RenderSource.cancel] ne pouvait pas encore lui
     * relayer, la finit sans qu'elle tourne (point 5). Le test la fait venir là, et seulement là : l'ouverture ne se dit
     * annulée que lue depuis `RenderSource.probed`, sur le fil de la session.
     */
    @Test
    fun aCancellationJustBeforeTheProbeIsQueuedEndsItUnrun() {
        val probes = AtomicInteger()
        val prober = EncryptionProber { channel, password, memory, checkpoint ->
            probes.incrementAndGet()
            DocumentOpener.probe(channel, password, memory, checkpoint)
        }
        val request = rawRequest()
        val source = RenderSource(request, rulesInThisProcess(prober = prober), ::readFromProbed)
        val workspace = Workspaces(WorkspaceRef.rootIn(context), DiskSpace.of(context)).resolve(request.workspace)

        ParcelFileDescriptor.open(Corpus.file(OWNER_ONLY), ParcelFileDescriptor.MODE_READ_ONLY).use { file ->
            assertThrows(JobCancelledException::class.java) { source.opened(file, workspace) }
        }
        assertThat(probes.get()).isEqualTo(0)
    }

    /**
     * Une ouverture annulée pendant que sa sonde tourne attend sa fin (point 5) : la sonde passe son dernier point
     * d'annulation, puis rend la main plus tard ([ProbeEncryption.LATE]) ; la session ne finit qu'après elle, sans
     * aller à PdfRenderer. Servie dans ce processus, pour lire l'ordre des deux fins.
     */
    @Test
    fun anOpeningCancelledWhileItsProbeRunsWaitsForItsEnd() {
        val request = rawRequest(password = ProbeEncryption.LATE)
        val listener = HeldListener()
        val raster = CountingOpener()
        val rules = rulesInThisProcess(raster = raster, prober = ProbeEncryption)
        val session = servedInThisProcess(listener, request, opener(Corpus.file(OWNER_ONLY)), rules)
        assertThat(waitUntil(TIMEOUT_MILLIS) { marked(request.workspace, ProbeEncryption.BLOCKED) }).isTrue()

        session.cancel()

        assertThat(awaited(listener.notOpened).end).isEqualTo(JobEnd.Cancelled)
        assertThat(marked(request.workspace, ProbeEncryption.PROBED)).isTrue()
        assertThat(raster.opens.get()).isEqualTo(0)
    }

    /**
     * La sonde ne charge aucun flux : le plafond des chiffrés, qui borne ceux que PdfBox lit entiers dans le tas, ne
     * l'arrête pas. Un chiffré au-delà de lui qui demande un mot de passe est refusé par elle, sans aller à PdfRenderer,
     * qu'un refus perd sous Android 8 (B6). Servie dans ce processus, sous ce plafond resserré.
     */
    @Test
    fun aProbeReadsAnEncryptedFileBeyondTheCeilingOfEncryptedFiles() {
        val listener = HeldListener()
        val raster = CountingOpener()
        val rules = rulesInThisProcess(raster = raster, inputLimits = tightened(encryptedInputBytes = 1))
        servedInThisProcess(listener, rawRequest(), opener(Corpus.file(ENCRYPTED)), rules)

        assertThat(awaited(listener.notOpened).end).isEqualTo(JobEnd.Refused(listOf(Refusal.PasswordRequired)))
        assertThat(raster.opens.get()).isEqualTo(0)
    }

    /**
     * Une sonde qui ne lit pas son point d'annulation (PdfBox qui boucle, [ProbeEncryption.DEAF]) : l'ouverture
     * annulée, le chien de garde arrête `:probe` après la grâce (B.1).
     */
    @Test
    fun anOpeningWhoseProbeNeverYieldsGetsTheEngineStopped() {
        val workspace = newWorkspace()
        val opening = scope.launch { openingOf(OWNER_ONLY, ProbeEncryption.DEAF, workspace) }
        assertThat(waitUntil(TIMEOUT_MILLIS) { marked(workspace, ProbeEncryption.BLOCKED) }).isTrue()
        val probePid = checkNotNull(pidOf(PROBE))

        runBlocking { opening.cancelAndJoin() }

        assertThat(waitUntil(GRACE_MILLIS + DEATH_MILLIS) { pidOf(PROBE) != probePid }).isTrue()
    }

    /**
     * L'ouverture du chiffré « propriétaire seul » avec [password] par [engine] seul, sans le client des sessions : [use]
     * reçoit son écouteur, puis son entrée se ferme.
     */
    private fun <T> openingRaw(engine: IEngineService, password: Password?, use: (HeldListener) -> T): T {
        val listener = HeldListener()
        return InputSource(listOf(InputRef(0)), opener(Corpus.file(OWNER_ONLY))).use { source ->
            engine.openSession(rawRequest(password = password), source, listener)
            use(listener)
        }
    }

    /** L'ouverture du fichier [name] du corpus avec [password], dans [workspace], par le client des sessions. */
    private suspend fun openingOf(name: String, password: Password?, workspace: WorkspaceRef) =
        sessions.open(InputRef(0), password, workspace, analysis = false, opener(Corpus.file(name)))

    /** [session] fermée, et sa fin vue : sa place est libre pour la suivante. */
    private fun closed(session: Session) {
        session.close()
        ended(session)
    }

    /** La sonde des tests a laissé la marque [mark] dans `scratch/` de [workspace]. */
    private fun marked(workspace: WorkspaceRef, mark: String): Boolean =
        File(directoryOf(workspace), "${Workspace.SCRATCH}/$mark").exists()

    /** Ce que PdfRenderer dessine de la première page de [file] ouvert avec [password], dans ce processus. */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun referenceWith(file: File, password: Password): Bitmap {
        val params = LoadParams.Builder().setPassword(password.text).build()
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return PdfRenderer(descriptor, params).use { reference(it, 0, FRAME) }
    }

    /** Ce fil lit l'annulation depuis `RenderSource.probed`. */
    private fun readFromProbed(): Boolean = Thread.currentThread().stackTrace.any {
        it.className == RenderSource::class.java.name && it.methodName == "probed"
    }

    /** PdfRenderer, qui compte ses ouvertures. */
    private class CountingOpener : RasterOpener by PdfRendererOpener {
        val opens = AtomicInteger()

        override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
            opens.incrementAndGet()
            return PdfRendererOpener.open(file, password)
        }
    }

    /**
     * L'exécution de [plan] sous [id], lancée par [engine] seul, sur [document] : aucun client ne l'abandonne ni
     * n'arrête `:probe` à sa fin. [inTheTool] vient à sa première progression dans l'outil ([isInTheTool]), [end] à sa
     * fin ; fermée, son entrée se ferme.
     */
    private inner class RawJob(engine: IEngineService, plan: AcceptedPlan<*>, id: Long) : AutoCloseable {
        val inTheTool = CompletableDeferred<Unit>()
        val end = CompletableDeferred<JobEnd>()
        private val source = InputSource(plan.request.inputs, readsDocument)

        init {
            val listener = JobListener(
                onProgress = { done, total -> if (JobEvent.Progress(done, total).isInTheTool()) inTheTool.complete(Unit) },
                onFinished = { end.complete(it) },
            )
            val stage = JobStage.Run(plan.seen, plan.fingerprint, plan.consented)
            engine.start(JobRequest(id, plan.request, stage), source, listener)
        }

        override fun close() = source.close()
    }

    private companion object {
        /** Les identifiants des tâches lancées par le binder seul, autres que celui de la session ([RAW_SESSION_ID]). */
        const val RUNNING_JOB_ID = RAW_SESSION_ID + 1
        const val QUEUED_JOB_ID = RAW_SESSION_ID + 2
    }
}
