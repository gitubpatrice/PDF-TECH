package com.pdftech.pdf_tech.engine.service

import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.client.Frontier
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.Passage
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.RenderReply
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.SessionTaskRequest
import com.pdftech.pdf_tech.engine.client.TaskEnd
import com.pdftech.pdf_tech.engine.client.callerIsThisApp
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.document.closeQuietly
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.service.ServedOpening.NotOpened
import com.pdftech.pdf_tech.engine.service.ServedOpening.Ready
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.Workspaces
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.withLock

/**
 * Les règles des sessions de la visionneuse, que le service reçoit (D-062, B) : l'ouvreur de leurs documents ; leurs
 * plafonds ([SessionLimits]) ; l'attente d'une place tenue par une session qui se ferme (B3 ; B.4, points 3 et 6) ;
 * l'ouverture de PdfBox de son analyse ([PdfBoxOpener]) et sa sonde de chiffrement ([EncryptionProber]).
 */
internal class SessionRules(
    val raster: RasterOpener,
    val limits: SessionLimits,
    val placeWaitMillis: Long = Frontier.RELEASE_MILLIS,
    val pdfBox: PdfBoxOpener = PdfBoxOpener(DocumentOpener::open),
    val prober: EncryptionProber = EncryptionProber(DocumentOpener::probe),
)

/**
 * Les plafonds d'une session : [input], ce qu'elle lit de son entrée avant PdfRenderer ([RenderSource]), la copie d'un tube
 * (B5.1), sa sonde de chiffrement et la détection d'une révision cachée (B.5) ; [analysis], son analyse (B.4, point 4) ;
 * [pageCharacters], les caractères que lit une tâche d'une page (D.1) ; [overlay], le calque des annotations d'une page (D.4).
 */
internal class SessionLimits(
    val input: ToolLimits,
    val analysis: ToolLimits,
    val pageCharacters: Int,
    val overlay: OverlayLimits,
)

/** Ce que le service donne à chacune de ses sessions : les espaces de travail de l'appli, et ses règles. */
internal class SessionSupport(val workspaces: Workspaces, val rules: SessionRules)

/**
 * Une session de la visionneuse dans `:pdf` (D-062, B) : un document ouvert par PdfRenderer, dont l'appli rend les
 * pages jusqu'à ce qu'elle le ferme.
 *
 * Sa machine d'état (B2) : `OPENING → OPEN → CLOSING → RELEASED`, ou `OPENING → RELEASED` quand elle ne s'ouvre pas.
 * L'ouverture, l'analyse ([SessionAnalysis], B.4) et la libération se font sur son fil ; un rendu, sur le fil du Binder
 * qui le reçoit, sous le verrou de rendu du processus (B7). Une seule transition vers `RELEASED` ([release]) : elle
 * ferme les documents et l'entrée, rend la place (B3), cesse de surveiller le client, et le lui dit, une fois.
 *
 * Son écouteur ([listener]) est aussi le jeton du client : sa mort ferme la session, et fait arrêter `:pdf` par
 * [stopAfterGrace] si elle n'est pas libérée à temps (B8). Pendant l'ouverture, elle s'annule par son identifiant,
 * comme une tâche ([JobTable]) ; elle s'en fait oublier ([forget]) dès que l'ouverture a fini.
 */
internal class ServedSession(
    private val request: SessionRequest,
    private val inputs: IInputSource,
    private val listener: ISessionListener,
    private val support: SessionSupport,
    private val forget: (ServedSession) -> Unit,
    private val stopAfterGrace: (still: () -> Boolean) -> Unit,
) : JobTable.Entry {
    private enum class State { OPENING, OPEN, CLOSING, RELEASED }

    private val state = AtomicReference(State.OPENING)
    private val cancelled = AtomicBoolean(false)
    private val rendering = AtomicBoolean(false)
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-session") }
    private val binder = SessionBinder(this)
    private val source = RenderSource(request, support.rules, cancelled::get)

    // Le tas de `:pdf` est épuisé : le processus s'arrête, de lui-même si le client ne le fait pas. Vrai au premier.
    private val exhausted = { EngineRuntime.exhaust().also { first -> if (first) stopAfterGrace { true } } }
    private val analysis = SessionAnalysis(
        request,
        support.rules,
        listener,
        open = { state.get() == State.OPEN },
        originalChanged = { close(originalChanged = true) },
        exhausted = exhausted,
    )

    // Écrits par les tâches, lus par les rendus, sous le verrou de rendu.
    private val overlays = PageOverlays(support.rules.raster)

    /** Ses tâches sur le document analysé (D.2.3), qui passent sur son fil, après l'analyse. */
    val tasks = SessionTasks(
        workOf = { SessionWork.of(it, support.rules.limits, overlays) },
        step = analysis::step,
        post = thread::execute,
    )
    private val clientDeath = IBinder.DeathRecipient {
        cancel()
        close()
        stopAfterGrace { !released }
    }

    // Ce que la session tient : pris pendant l'ouverture, rendu à la libération, l'une et l'autre sur son fil.
    private var place = false
    private var input: ParcelFileDescriptor? = null

    // Lus aussi par les rendus, sous le verrou de rendu ; posés par l'ouverture, avant que la session soit ouverte. Ce
    // que lit la session ([file]), et si PdfRenderer en a ouvert l'original, plutôt qu'une copie qui ne change pas.
    private lateinit var file: SessionInput.Readable
    private var showsOriginal = false
    private lateinit var mark: RenderMark

    @Volatile
    private var document: RasterDocument? = null

    override val id: Long get() = request.id

    /** Libérée : plus rien d'elle ne tient dans `:pdf`. */
    val released: Boolean get() = state.get() == State.RELEASED

    /**
     * Surveille la mort du client, puis ouvre la session sur son fil (B5) ; faux si le client est déjà mort : personne
     * n'attend cette session, qui ne s'ouvre pas.
     */
    fun start(): Boolean = try {
        listener.asBinder().linkToDeath(clientDeath, 0)
        thread.execute(::open)
        true
    } catch (expected: RemoteException) {
        false
    }

    /** Refuse l'ouverture avant de l'avoir commencée : [end] est tout ce que le client en saura. */
    fun refuse(end: JobEnd) {
        sent { listener.notOpened(JobResult(end)) }
    }

    /**
     * Annule l'ouverture : elle finit en `Cancelled` à son prochain point d'annulation, cesse d'attendre une place, ou
     * finit la sonde de chiffrement qui attendait la voie « outil » (B.5).
     */
    override fun cancel() {
        cancelled.set(true)
        source.cancel()
        EngineRuntime.sessions.wake()
    }

    /**
     * Ferme la session (B8) : plus rien ne s'y rend, et sa libération suit sur son fil, sans que l'appelant l'attende.
     * Sans effet hors de `OPEN` : pendant l'ouverture, c'est [cancel] qui l'arrête. [originalChanged] : `:pdf` la perd de
     * lui-même, l'original changé (C.1, point 4) ; le client l'apprend avant que la libération soit postée.
     */
    fun close(originalChanged: Boolean = false) {
        if (!state.compareAndSet(State.OPEN, State.CLOSING)) return
        if (originalChanged) sent { listener.originalChanged() }
        // Son analyse attend peut-être la place analysée : elle cesse d'attendre, et la libération suit.
        EngineRuntime.analysedPlace.wake()
        tasks.close()
        thread.execute { release { listener.released() } }
    }

    /**
     * Rend la page [page] cadrée par [frame] (B7). Un seul rendu en vol : un second, pendant le premier, est refusé
     * (`Busy`) ; le client les fait l'un après l'autre. Une page hors du document, ou dont le cadre manque la page, ne
     * se rend pas (`PageUnrenderable`).
     */
    fun render(page: Int, frame: PageFrame): RenderResult = when {
        state.get() != State.OPEN -> RenderResult.Ended
        !rendering.compareAndSet(false, true) -> RenderResult.Busy
        else -> try {
            EngineRuntime.renderLock.withLock { answered(exhausted) { renderedNow(page, frame) } }
        } finally {
            rendering.set(false)
        }
    }

    /**
     * Sous le verrou de rendu : une session fermée pendant que son rendu l'attendait ne rend plus rien (B8), ni une
     * session d'un processus qui va s'arrêter, son tas épuisé (C.2) ou PdfRenderer perdu (B6). L'original que PdfRenderer
     * lirait, changé depuis l'ouverture, perd la session (C.1, point 4). Le rendu passe sous sa marque (A3), puis le calque de
     * la page, s'il est prêt, se dessine par-dessus (D.4.3) ; son refus peut perdre PdfRenderer, et le processus s'arrête : le
     * client le fait en le lisant, sinon `:pdf` lui-même.
     */
    private fun renderedNow(page: Int, frame: PageFrame): RenderResult {
        val stopping = EngineRuntime.isExhausted || support.rules.raster.isSpoiled
        val open = document?.takeIf { state.get() == State.OPEN && !stopping }
        return when {
            open == null -> RenderResult.Ended
            showsOriginal && file.hasChanged -> RenderResult.Ended.also { close(originalChanged = true) }
            page !in 0 until open.pages -> RenderResult.PageUnrenderable
            else -> mark.around(Passage(page)) { open.render(page, frame) }
                ?.let { overlays.composed(page, it, frame, mark) }
                ?.also { if (it == RenderResult.OverlayRefused) stopAfterGrace { true } }
                ?: RenderResult.PageUnrenderable
        }
    }

    /**
     * L'ouverture (B5), sur le fil de la session. Prête et pas annulée, la session est `OPEN`, le client l'apprend
     * (`opened`), et l'analyse suit ; annulée pendant qu'elle le lui disait (la mort du client, un abandon), elle se
     * ferme aussitôt. Sinon elle se libère, et le client apprend pourquoi (`notOpened`).
     */
    private fun open() {
        val opening = endingIn(::NotOpened) { opening() }
        // Une annulation par l'identifiant qui arrive ensuite vise une session ouverte : le client défait l'ouverture
        // qu'il a abandonnée en fermant la session.
        forget(this)
        if (opening is Ready && !cancelled.get() && state.compareAndSet(State.OPENING, State.OPEN)) {
            val pages = opening.document.pages
            val told = sent { listener.opened(binder, pages, opening.firstPage, opening.hidesRevisions) }
            if (told && !cancelled.get()) analysis.run(file, opening.workspace, pages) else close()
        } else {
            val notOpened = opening as? NotOpened ?: NotOpened(JobEnd.Cancelled)
            val end = notOpened.end
            // Le client arrête `:pdf` à la réception ; s'il ne le fait pas, `:pdf` s'arrête lui-même (§3, B6). Un tas
            // épuisé dans la sonde a déjà épuisé le processus, sur la voie ([PriorityTask]).
            if (end.exhaustsEngine) EngineRuntime.exhaust()
            if (end.exhaustsEngine || notOpened.spoilsRenderer) stopAfterGrace { true }
            release { listener.notOpened(JobResult(end, notOpened.spoilsRenderer)) }
        }
    }

    private fun opening(): ServedOpening {
        // Épuisé, le processus va s'arrêter : rien n'y commence plus. Perdu (B6), de même, mais il se lit sous le verrou.
        if (EngineRuntime.isExhausted) return NotOpened(JobEnd.Failed(Failure.EngineStopped))
        // Résolu une fois (B4) : une seconde résolution viderait le `scratch/` de la session vivante.
        val workspace = support.workspaces.resolve(request.workspace)
        place = EngineRuntime.sessions.take(support.rules.placeWaitMillis, cancelled::get)
        return when {
            cancelled.get() -> NotOpened(JobEnd.Cancelled)
            !place -> NotOpened(JobEnd.Refused(listOf(Refusal.TooManySessions)))
            else -> rendered(workspace)
        }
    }

    /**
     * Le document de l'entrée, ouvert par PdfRenderer (B5). L'entrée d'abord, telle qu'il la lit ([SessionInput]) : un
     * tube copié dans `input/` de [workspace], sous le plafond de taille des sessions (B5.1). La session tient ce
     * qu'elle lit ([input]) jusqu'à sa libération. Puis ce que PdfRenderer en montre, et son ouverture ([source], B.5) ;
     * la session tient son document, et la marque de ses rendus (A3).
     */
    private fun rendered(workspace: Workspace): ServedOpening {
        val given = inputs.openInput(request.input).also { input = it }
        when (val readable = SessionInput.of(given, request.input, workspace, support.rules.limits.input, cancelled::get)) {
            is SessionInput.Readable -> file = readable
            is SessionInput.Refused -> return NotOpened(JobEnd.Refused(readable.reasons))
        }
        input = file.descriptor
        if (cancelled.get()) throw JobCancelledException()
        return source.opened(file.descriptor, workspace).also { opening ->
            if (opening is Ready) {
                mark = opening.mark
                showsOriginal = opening.showsOriginal
                document = opening.document
            }
        }
    }

    /**
     * La seule transition vers `RELEASED` (B2, B8), sur le fil de la session : sous le verrou de rendu, que le rendu en
     * cours rend en finissant, le document, les calques et l'entrée se ferment ; puis celui de PdfBox, s'il a été analysé (B.4), sur
     * son propre descripteur ; la place et la surveillance du client ; son binder la lâche ; puis [say] le dit au client.
     * Plus rien ne passe ensuite sur ce fil.
     */
    private fun release(say: () -> Unit) {
        EngineRuntime.renderLock.withLock {
            document?.close()
            document = null
            overlays.close()
            input?.closeQuietly()
            input = null
        }
        analysis.close()
        if (place) EngineRuntime.sessions.give()
        place = false
        listener.asBinder().unlinkToDeath(clientDeath, 0)
        state.set(State.RELEASED)
        binder.letGo()
        thread.shutdown()
        sent(say)
    }
}

/** Ce qu'a donné l'ouverture d'une session : la session prête, ou la fin qui l'en a empêchée. */
internal sealed interface ServedOpening {
    /**
     * Ouverte par PdfRenderer : [document], rendu sous [mark] (A3), et la taille de sa première page ; [showsOriginal] :
     * il lit l'entrée de la session, et non une copie réécrite (B.5.3) ; [workspace], celui où elle s'analyse (B.4) ;
     * [hidesRevisions], ce que dit `Session.hidesRevisions` (B.5).
     */
    class Ready(
        val document: RasterDocument,
        val firstPage: PageSize,
        val mark: RenderMark,
        val showsOriginal: Boolean,
        val workspace: Workspace,
        val hidesRevisions: Boolean,
    ) : ServedOpening

    /** [end], et si le refus a perdu PdfRenderer pour le processus ([spoilsRenderer], B6). */
    class NotOpened(val end: JobEnd, val spoilsRenderer: Boolean = false) : ServedOpening
}

/**
 * Le binder d'une session, que reçoit le client (`opened`). Il ne sert que les processus de cette appli, et ses appels
 * ne lèvent pas (R-22).
 *
 * Il ne tient sa session que jusqu'à sa libération ([letGo]). L'appli garde le proxy de ce binder autant qu'elle veut,
 * ce qui le garde vivant dans `:pdf` ; la session tient l'écouteur de l'appli, ce qui le garde vivant chez elle. Sans
 * cette rupture, chaque session libérée resterait dans les deux processus : un cycle d'un processus à l'autre, qu'aucun
 * des deux ramasse-miettes ne voit.
 */
private class SessionBinder(session: ServedSession) : ISession.Stub() {
    @Volatile
    private var session: ServedSession? = session

    /** La session est libérée : ce binder ne la sert plus, et ne la retient plus. */
    fun letGo() {
        session = null
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    override fun render(page: Int, frame: PageFrame): RenderReply =
        RenderReply(session?.render(page, frame) ?: RenderResult.Ended)

    /** Arrivée après la libération, une tâche finit aussitôt : le client attend toujours une fin. */
    override fun start(request: SessionTaskRequest, listener: ISessionTaskListener) {
        val tasks = session?.tasks
        if (tasks == null) sent { listener.finished(TaskEnd(SessionTaskEnd.Unavailable)) } else tasks.start(request, listener)
    }

    override fun cancel(id: Long) {
        session?.tasks?.cancel(id)
    }

    override fun acknowledge(id: Long) {
        session?.tasks?.acknowledge(id)
    }

    override fun close() {
        session?.close()
    }
}

/**
 * La réponse de [render], qui ne lève pas (R-22). Ce qu'il lève, sur une page hostile à PdfRenderer, la dit impossible à
 * rendre, et la session continue (B6). Un tas épuisé, sous toute forme ([meansOutOfMemory]), épuise le processus
 * ([exhausted], vrai la première fois) : le client l'apprend une fois, et l'arrête (C.2).
 */
// TooGenericExceptionCaught : ce que lèvent PdfRenderer et l'allocation d'une image, une issue (R-22).
@Suppress("TooGenericExceptionCaught")
private inline fun answered(exhausted: () -> Boolean, render: () -> RenderResult): RenderResult = try {
    render()
} catch (expected: Throwable) {
    when {
        !expected.meansOutOfMemory() -> RenderResult.PageUnrenderable
        exhausted() -> RenderResult.Exhausted
        else -> RenderResult.Ended
    }
}
