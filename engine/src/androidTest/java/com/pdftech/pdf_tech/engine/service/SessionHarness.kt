package com.pdftech.pdf_tech.engine.service

import android.app.Service
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.Process
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.client.ClientSession
import com.pdftech.pdf_tech.engine.client.EngineConnection
import com.pdftech.pdf_tech.engine.client.EngineJobs
import com.pdftech.pdf_tech.engine.client.EngineProcess
import com.pdftech.pdf_tech.engine.client.EngineSessions
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputSource
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.RenderReply
import com.pdftech.pdf_tech.engine.client.SessionCalls
import com.pdftech.pdf_tech.engine.client.SessionListener
import com.pdftech.pdf_tech.engine.client.SessionOpening
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.TaskPart
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageRender
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Rendering
import com.pdftech.pdf_tech.engine.contract.Session
import com.pdftech.pdf_tech.engine.contract.SessionState
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import com.pdftech.pdf_tech.engine.document.Corpus
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.Limits
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.raster.PdfRendererOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.write.DiskSpace
import com.pdftech.pdf_tech.engine.write.Workspaces
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ce que partagent les tests des sessions de la visionneuse d'un processus à l'autre (D-062, B) : le processus du test
 * tient la place de l'appli, `:probe` celle de `:pdf`, avec le vrai binder du service et le vrai PdfRenderer, que
 * [ProbeRaster] ralentit, ou fait mourir, à la demande. Le client des sessions ([sessions]) a son processus ([process]).
 * Les places des sessions valent pour `:probe` entier : ce qu'un test ouvre, [closeAll] le ferme et en attend la fin,
 * pour que le suivant les trouve libres.
 *
 * Les tests des sessions s'en servent : [SessionTest] (l'ouverture, le rendu, les refus, la fermeture), ceux de
 * l'analyse (B.4 : [SessionAnalysisTest], [SessionAnalysisCorpusTest], [SessionRanksTest]), du chiffrement et des
 * révisions (B.5 : [SessionEncryptionTest], [SessionRevisionsTest], [SessionCopyTest], la voie de chaque ouverture du
 * corpus, [SessionRouteCorpusTest]), [SessionLossTest] (les morts
 * de `:probe`, et ce que chaque session en perd), et [RenderMeasuresTest], sur le vrai service ([serviceClass]), dans
 * `:pdf`.
 */
internal abstract class SessionHarness(
    serviceClass: Class<out Service> = ProbeService::class.java,
) : FrontierHarness(serviceClass) {
    protected val process = EngineProcess(context, service)
    protected val sessions = sessionsOf(process)
    private val opened = CopyOnWriteArrayList<Session>()

    @After
    fun closeAll() {
        opened.forEach(Session::close)
        opened.forEach(::ended)
    }

    /**
     * Un client des sessions de [process], qui laisse la grâce courte de la sonde à une ouverture abandonnée, et
     * [renderMillis] à chaque rendu.
     */
    protected fun sessionsOf(process: EngineProcess, renderMillis: Long = Frontier.RENDER_MILLIS) =
        EngineSessions(context, process, Dispatchers.IO, scope, GRACE_MILLIS, renderMillis)

    /** L'ouverture de [file] dans [workspace] ; une session ouverte sera fermée à la fin du test. */
    protected fun openOutcome(file: File = document, workspace: WorkspaceRef = newWorkspace()): Outcome<Session> =
        openOutcome(opener(file), workspace)

    /**
     * L'ouverture de ce que donne [source] dans [workspace], par [client], avec l'analyse si [analysis] la demande, et
     * [password] ; une session ouverte sera fermée à la fin du test. Seuls les tests de l'analyse la demandent : les
     * rendus et les places des autres n'en dépendent pas.
     */
    protected fun openOutcome(
        source: InputOpener,
        workspace: WorkspaceRef = newWorkspace(),
        client: EngineSessions = sessions,
        analysis: Boolean = false,
        password: Password? = null,
    ): Outcome<Session> = tracked(TIMEOUT_MILLIS) { client.open(InputRef(0), password, workspace, analysis, source) }

    /** L'issue de [opening], qui doit venir dans [millis] ; une session ouverte sera fermée à la fin du test. */
    protected fun tracked(millis: Long, opening: suspend () -> Outcome<Session>): Outcome<Session> =
        runBlocking { withTimeout(millis) { opening() } }.also { if (it is Outcome.Done) opened += it.value }

    protected fun open(
        file: File = document,
        workspace: WorkspaceRef = newWorkspace(),
        client: EngineSessions = sessions,
        analysis: Boolean = false,
        password: Password? = null,
    ): Session = (openOutcome(opener(file), workspace, client, analysis, password) as Outcome.Done).value

    protected fun render(session: Session, page: Int, frame: PageFrame): Rendering =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.render(page, frame) } }

    /** La fin de [session], qui doit venir. */
    protected fun ended(session: Session): SessionState =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.state.first { it is SessionState.Ended } } }

    /** L'issue de l'analyse de [session], qui doit venir (D-062, B.4). */
    protected fun analysed(session: Session): SessionState =
        runBlocking { withTimeout(TIMEOUT_MILLIS) { session.state.first { it != SessionState.Analysing } } }

    /**
     * L'issue de l'analyse d'une session de [file], fermée et libérée avant la suivante : sa place analysée est libre
     * pour elle ; nulle si la session ne s'ouvre pas. Son ouverture a le délai de sa taille ([timeoutFor]) : sous
     * Android 8, un chiffré se copie en entier avant de se montrer (B.5.3, la copie de précaution). [refused] reçoit ce qui
     * l'a empêchée de s'ouvrir.
     */
    protected fun analysisOf(file: File, refused: (Outcome<Session>) -> Unit = {}): SessionState? {
        val opening = tracked(timeoutFor(file)) {
            sessions.open(InputRef(0), null, newWorkspace(), analysis = true, opener(file))
        }
        if (opening !is Outcome.Done) {
            refused(opening)
            return null
        }
        val outcome = analysed(opening.value)
        opening.value.close()
        ended(opening.value)
        return outcome
    }

    protected fun <T> awaited(deferred: Deferred<T>): T = runBlocking { withTimeout(TIMEOUT_MILLIS) { deferred.await() } }

    /** [session] rend la page [page] de [file], cadrée par [frame], comme PdfRenderer la dessine. */
    protected fun assertRendersAsPdfRenderer(
        session: Session,
        page: Int = 0,
        frame: PageFrame = FRAME,
        file: File = document,
    ) {
        val rendered = render(session, page, frame) as Rendering.Rendered
        assertThat(rendered.image.sameAs(reference(file, page, frame))).isTrue()
    }

    /**
     * Ce que PdfRenderer dessine de [page] de [file] dans ce processus, comme la visionneuse le demande : fond blanc,
     * cadre de [PageFit]. Écrit ici à part, sans le code du moteur : c'est l'oracle de son rendu.
     */
    protected fun reference(file: File, page: Int, frame: PageFrame): Bitmap =
        rendererOf(file).use { reference(it, page, frame) }

    /** Ce que [renderer], déjà ouvert, dessine de [page] cadrée par [frame] : la page ouverte, l'image, le dessin. */
    protected fun reference(renderer: PdfRenderer, page: Int, frame: PageFrame): Bitmap =
        renderer.openPage(page).use { opened ->
            val plan = checkNotNull(PageFit.render(PageSize(opened.width.toFloat(), opened.height.toFloat()), frame))
            Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
                opened.render(this, null, transformOf(plan), PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }

    /** Une copie de [from] que le test peut changer sous une session : les fichiers du corpus servent à tous. */
    protected fun changeable(from: File = document): File =
        from.copyTo(File(directoryOf(newWorkspace()), "original.pdf"))

    /** Recule la date de [file], ses octets laissés : ce qui change le moins un fichier, et suffit à le dire changé. */
    protected fun redate(file: File) =
        check(file.setLastModified(file.lastModified() - REDATED_MILLIS)) { "date de ${file.name} inchangée" }

    protected fun rendererOf(file: File) = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))

    private fun transformOf(plan: PageRender) = Matrix().apply {
        setScale(plan.scale, plan.scale)
        postTranslate(plan.dx, plan.dy)
    }

    /** Une demande d'ouverture par le binder du service, sans le client des sessions, dans un espace neuf. */
    protected fun rawRequest(
        id: Long = RAW_SESSION_ID,
        input: InputRef = InputRef(0),
        analysis: Boolean = false,
        password: Password? = null,
    ) = SessionRequest(id, input, password, newWorkspace(), analysis)

    /**
     * Une session ouverte dans ce processus, hors du service, selon [request] et [rules], sur ce que donne [inputs]
     * ([document] par défaut), que [listener] écoute comme l'appli : ses appels lui arrivent sur le fil de la session,
     * sans le Binder.
     */
    protected fun servedInThisProcess(
        listener: ISessionListener,
        request: SessionRequest = rawRequest(),
        inputs: InputOpener = readsDocument,
        rules: SessionRules = rulesInThisProcess(),
    ) = ServedSession(
        request,
        InputSource(listOf(InputRef(0)), inputs),
        listener,
        SessionSupport(workspacesHere(), rules),
        forget = {},
        stopAfterGrace = {},
    ).also { check(it.start()) { "session non démarrée" } }

    /** Les espaces des sessions servies dans ce processus. */
    protected fun workspacesHere(): Workspaces = Workspaces(WorkspaceRef.rootIn(context), DiskSpace.of(context)).forSessions()

    /**
     * Les règles des sessions de ce processus : PdfRenderer, ou [raster] ; les plafonds de Pivoter avant PdfRenderer,
     * ou [inputLimits] ; ceux de l'analyse de la production sur son tas, ou [analysisLimits] ; aucune attente d'une
     * place, ou [placeWaitMillis] ; l'ouverture de PdfBox de la production (l'analyse, la copie réécrite), ou [pdfBox] ;
     * la sonde de chiffrement de la production, ou [prober] ; les plafonds du calque de la production, ou [overlay].
     */
    // LongParameterList : un paramètre par règle de `SessionRules`, chacun à sa valeur de production par défaut.
    @Suppress("LongParameterList")
    protected fun rulesInThisProcess(
        raster: RasterOpener = PdfRendererOpener,
        inputLimits: ToolLimits = Limits.ROTATE,
        analysisLimits: ToolLimits = Tools.ofThisProcess().sessionLimits.analysis,
        placeWaitMillis: Long = 0,
        pdfBox: PdfBoxOpener = PdfBoxOpener(DocumentOpener::open),
        prober: EncryptionProber = EncryptionProber(DocumentOpener::probe),
        overlay: OverlayLimits = Tools.ofThisProcess().sessionLimits.overlay,
    ) = SessionRules(raster, SessionLimits(inputLimits, analysisLimits, PAGE_CHARACTERS, overlay), placeWaitMillis, pdfBox, prober)

    /** [test] sur un lien du service de la sonde, délié à la fin. */
    protected fun withLink(test: (EngineConnection) -> Unit) {
        val link = EngineConnection(context, service)
        try {
            test(link)
        } finally {
            link.close()
        }
    }

    /**
     * [use] reçoit le binder d'une sonde patiente ([PatientProbeService]), par un lien à lui, et un client de ses tâches,
     * que rien n'arrête que le test : le service attend une heure avant de s'arrêter de lui-même, et le client des tâches
     * n'arrête `:probe` que si l'une des siennes épuise le tas. Ce que [use] lance par le binder seul a des écouteurs
     * qui ne font que noter. Le `:probe` d'avant est arrêté : celui-ci est neuf, et n'a jamais été épuisé. Puis il est
     * arrêté à son tour ([stopped]) : [use] a pu l'épuiser.
     */
    protected fun onAPatientProbe(
        probe: Class<out ProbeService> = PatientProbeService::class.java,
        use: (engine: IEngineService, jobs: EngineJobs) -> Unit,
    ) {
        pidOf(PROBE)?.let(::stopped)
        val component = ComponentName(context, probe)
        val link = EngineConnection(context, component)
        try {
            // [link] tient `:probe` : le client des tâches n'a pas à le tenir.
            val jobs = engineJobs(NEVER_MILLIS, EngineProcess(context, component))
            val engine = runBlocking { withTimeout(TIMEOUT_MILLIS) { checkNotNull(link.ready()) } }
            val probePid = checkNotNull(pidOf(PROBE))
            try {
                use(engine, jobs)
            } finally {
                stopped(probePid)
            }
        } finally {
            link.close()
        }
    }

    /** `:probe` [probePid] arrêté s'il vit encore, et sa mort vue : le test suivant en trouve un neuf. */
    protected fun stopped(probePid: Int) {
        if (pidOf(PROBE) == probePid) Process.killProcess(probePid)
        check(waitUntil(DEATH_MILLIS) { pidOf(PROBE) != probePid }) { ":probe toujours vivant" }
    }

    /**
     * Une session de l'appli servie par un binder qui ne rend rien (une réponse vide), qu'écoute [listener] ; [use] est
     * l'usage de `:pdf` qu'elle rend à sa fin.
     */
    protected fun clientSession(link: EngineConnection, listener: SessionListener, use: AutoCloseable) = ClientSession(
        SessionOpening.Opened(EMPTY, 1, PageSize(1f, 1f), hidesRevisions = false),
        link,
        listener,
        RenderMark(directoryOf(newWorkspace())),
        SessionCalls(Dispatchers.IO, scope, Frontier.RENDER_MILLIS, GRACE_MILLIS),
        use,
    )

    /**
     * L'écouteur d'une session ouverte par son binder : il garde le binder de la session, ses rangs ([pages]) et ce
     * qu'elle dit de ses révisions ([hidesRevisions]), et compte ses accusés.
     */
    protected class HeldListener : ISessionListener.Stub() {
        val opened = CompletableDeferred<ISession>()
        val notOpened = CompletableDeferred<JobResult>()
        val released = CompletableDeferred<Unit>()
        val releases = AtomicInteger()

        @Volatile
        var pages = 0
            private set

        @Volatile
        var hidesRevisions = false
            private set

        override fun opened(session: ISession, pages: Int, firstPage: PageSize, hidesRevisions: Boolean) {
            this.pages = pages
            this.hidesRevisions = hidesRevisions
            opened.complete(session)
        }

        override fun notOpened(result: JobResult) {
            notOpened.complete(result)
            opened.completeExceptionally(IllegalStateException("session non ouverte : ${result.end}"))
        }

        // L'issue de l'analyse : `SessionAnalysisTest` la regarde.
        override fun analysed() = Unit

        override fun renderOnly(reason: Int) = Unit

        override fun exhausted() = Unit

        override fun originalChanged() = Unit

        override fun released() {
            releases.incrementAndGet()
            released.complete(Unit)
        }
    }

    /** L'écouteur d'une tâche qui n'accuse rien. */
    protected class HeldTask : ISessionTaskListener.Stub() {
        val parts = AtomicInteger()
        val end = CompletableDeferred<SessionTaskEnd>()

        override fun partial(part: TaskPart) {
            parts.incrementAndGet()
        }

        override fun finished(end: TaskEnd) {
            this.end.complete(end.end)
        }
    }

    // Visible hors des sous-classes : `RewrittenCopyTest`, qui n'ouvre pas de session, nomme les mêmes fichiers.
    companion object {
        /** L'identifiant d'une session ouverte par le binder seul ; [EngineProcess] tire les siens au hasard. */
        const val RAW_SESSION_ID = 1L

        /**
         * Le binder d'une session dont chaque rendu donne une réponse vide (l'image qui n'a pas pu s'écrire dans la
         * réponse), et qui se ferme sans rien faire.
         */
        val EMPTY = object : ISession.Stub() {
            override fun render(page: Int, frame: PageFrame): RenderReply? = null

            override fun start(request: SessionTaskRequest, listener: ISessionTaskListener) = Unit

            override fun cancel(id: Long) = Unit

            override fun acknowledge(id: Long) = Unit

            override fun close() = Unit
        }

        /** Les caractères d'une page que lit une session servie dans le processus du test. */
        const val PAGE_CHARACTERS = 100_000

        /** Le recul d'une date ([redate]) : plusieurs secondes, l'API 26 n'en lisant pas la fraction. */
        const val REDATED_MILLIS = 10_000L

        const val COLUMN = 300
        val FRAME = PageFrame(COLUMN, maxPixels = COLUMN * COLUMN * PageFit.MAX_ASPECT.toLong())

        /** Le cadre que [ProbeRaster] rend lentement. */
        val SLOW = PageFrame(ProbeRaster.SLOW_WIDTH, maxPixels = ProbeRaster.SLOW_WIDTH * 1_000L)

        /** Le cadre que [ProbeRaster] rend après le ramasse-miettes et les finalisations de `:probe`. */
        val COLLECTING = PageFrame(ProbeRaster.COLLECTING_WIDTH, maxPixels = ProbeRaster.COLLECTING_WIDTH * 1_000L)

        /** Le rendu lent a passé le verrou et dort : un quart de son sommeil. */
        const val IN_FLIGHT_MILLIS = ProbeRaster.SLOW_MILLIS / 4

        /** Un chiffré « propriétaire seul » : le mot de passe utilisateur vide l'ouvre. */
        const val OWNER_ONLY = "chiffre-proprietaire-seul.pdf"

        /** Un propriétaire vide, un utilisateur qui ne l'est pas : PdfBox l'ouvre sans mot de passe, PDFium non. */
        const val EMPTY_OWNER = "limites/chiffre-proprietaire-vide.pdf"

        const val CERTIFICATE = "chiffre-certificat.pdf"
        const val UNKNOWN_ENCRYPTION = "limites/chiffre-filtre-inconnu.pdf"

        /** Le mot de passe d'aucun fichier du corpus. */
        const val WRONG_PASSWORD = "pas-le-bon"

        /** Les mots de passe utilisateur et propriétaire du chiffré [name] du corpus, tels que son générateur les écrit. */
        fun passwordsOf(name: String): Pair<Password, Password> =
            Corpus.standardEncrypted.getValue(name).let { Password(it.user!!) to Password(it.owner!!) }
    }
}
