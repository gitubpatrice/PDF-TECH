package com.pdftech.pdf_tech.engine.service

import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.client.RenderReply
import com.pdftech.pdf_tech.engine.client.RenderResult
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.callerIsThisApp
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.RasterDocument
import com.pdftech.pdf_tech.engine.raster.RasterOpener
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.pdftech.pdf_tech.engine.write.Workspaces
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.withLock

/**
 * Ce que le service donne à chacune de ses sessions : les espaces de travail de l'appli, l'ouvreur des documents à
 * rendre, et l'attente d'une place quand deux sessions sont ouvertes (D-062, B3).
 */
internal class SessionSupport(val workspaces: Workspaces, val raster: RasterOpener, val placeWaitMillis: Long)

/**
 * Une session de la visionneuse dans `:pdf` (D-062, B) : un document ouvert par PdfRenderer, dont l'appli rend les
 * pages jusqu'à ce qu'elle le ferme.
 *
 * Sa machine d'état (B2) : `OPENING → OPEN → CLOSING → RELEASED`, ou `OPENING → RELEASED` quand elle ne s'ouvre pas.
 * L'ouverture et la libération se font sur son fil ; un rendu, sur le fil du Binder qui le reçoit, sous le verrou de
 * rendu du processus (B7). Une seule transition vers `RELEASED` ([release]) : elle ferme le document et l'entrée, rend
 * la place (B3), cesse de surveiller le client, et le lui dit, une fois.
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
    private val clientDeath = IBinder.DeathRecipient {
        cancel()
        close()
        stopAfterGrace { !released }
    }

    // Ce que la session tient : pris pendant l'ouverture, rendu à la libération, l'une et l'autre sur son fil.
    private var place = false
    private var input: ParcelFileDescriptor? = null

    // Lu aussi par les rendus, sous le verrou de rendu.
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

    /** Annule l'ouverture : elle finit en `Cancelled` à son prochain point d'annulation, ou cesse d'attendre une place. */
    override fun cancel() {
        cancelled.set(true)
        EngineRuntime.sessions.wake()
    }

    /**
     * Ferme la session (B8) : plus rien ne s'y rend, et sa libération suit sur son fil, sans que l'appelant l'attende.
     * Sans effet hors de `OPEN` : pendant l'ouverture, c'est [cancel] qui l'arrête.
     */
    fun close() {
        if (state.compareAndSet(State.OPEN, State.CLOSING)) thread.execute { release { listener.released() } }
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
            EngineRuntime.renderLock.withLock { renderedNow(page, frame) }
        } finally {
            rendering.set(false)
        }
    }

    /** Sous le verrou de rendu : une session fermée pendant que son rendu l'attendait ne rend plus rien (B8). */
    private fun renderedNow(page: Int, frame: PageFrame): RenderResult {
        val open = document?.takeIf { state.get() == State.OPEN } ?: return RenderResult.Ended
        val image = if (page in 0 until open.pages) open.render(page, frame) else null
        return image?.let { RenderResult.Rendered(it.image, it.page) } ?: RenderResult.PageUnrenderable
    }

    /**
     * L'ouverture (B5), sur le fil de la session. Prête et pas annulée, la session est `OPEN`, et le client l'apprend
     * (`opened`) ; annulée pendant qu'elle le lui disait (la mort du client, un abandon), elle se ferme aussitôt. Sinon
     * elle se libère, et le client apprend pourquoi (`notOpened`).
     */
    private fun open() {
        val opening = endingIn(::NotOpened) { opening() }
        // Une annulation par l'identifiant qui arrive ensuite vise une session ouverte : le client défait l'ouverture
        // qu'il a abandonnée en fermant la session.
        forget(this)
        if (opening is Ready && !cancelled.get() && state.compareAndSet(State.OPENING, State.OPEN)) {
            if (!sent { listener.opened(binder, opening.pages, opening.firstPage) } || cancelled.get()) close()
        } else {
            val end = (opening as? NotOpened)?.end ?: JobEnd.Cancelled
            // Le client arrête `:pdf` à la réception ; s'il ne le fait pas, `:pdf` s'arrête lui-même (§3).
            if (end.exhaustsEngine && EngineRuntime.exhaust()) stopAfterGrace { true }
            release { listener.notOpened(JobResult(end)) }
        }
    }

    private fun opening(): Opening {
        if (EngineRuntime.isExhausted) return NotOpened(JobEnd.Failed(Failure.EngineStopped))
        // Résolu une fois (B4) : une seconde résolution viderait le `scratch/` de la session vivante.
        support.workspaces.resolve(request.workspace)
        place = EngineRuntime.sessions.take(support.placeWaitMillis, cancelled::get)
        return when {
            cancelled.get() -> NotOpened(JobEnd.Cancelled)
            !place -> NotOpened(JobEnd.Refused(listOf(Refusal.TooManySessions)))
            else -> rendered(inputs.openInput(request.input).also { input = it })
        }
    }

    /**
     * PdfRenderer, ouvert sous le verrou de rendu sur une copie du descripteur de l'entrée (B5.3) : il ferme le sien, et
     * PdfBox lira l'autre (B.4). Tant que la copie réécrite n'existe pas (B.5), un fichier qu'il refuse comme chiffré
     * demande un mot de passe.
     */
    private fun rendered(file: ParcelFileDescriptor): Opening {
        if (cancelled.get()) throw JobCancelledException()
        val copy = file.dup()
        var kept = false
        try {
            return EngineRuntime.renderLock.withLock {
                when (val opened = support.raster.open(copy)) {
                    is RasterOpening.Opened -> {
                        document = opened.document
                        kept = true
                        Ready(opened.document.pages, opened.document.pageSize(0))
                    }
                    RasterOpening.Encrypted -> NotOpened(JobEnd.Refused(listOf(Refusal.PasswordRequired)))
                    RasterOpening.Unreadable -> NotOpened(JobEnd.Refused(listOf(Refusal.Unreadable)))
                }
            }
        } finally {
            if (!kept) copy.closeQuietly()
        }
    }

    /**
     * La seule transition vers `RELEASED` (B2, B8), sur le fil de la session : sous le verrou de rendu, que le rendu en
     * cours rend en finissant, le document se ferme ; puis l'entrée, la place et la surveillance du client ; son binder
     * la lâche ; puis [say] le dit au client. Plus rien ne passe ensuite sur ce fil.
     */
    private fun release(say: () -> Unit) {
        EngineRuntime.renderLock.withLock {
            document?.close()
            document = null
        }
        input?.closeQuietly()
        input = null
        if (place) EngineRuntime.sessions.give()
        place = false
        listener.asBinder().unlinkToDeath(clientDeath, 0)
        state.set(State.RELEASED)
        binder.letGo()
        thread.shutdown()
        sent(say)
    }

    /** Ce qu'a donné l'ouverture : la session prête, ou la fin qui l'en a empêchée. */
    private sealed interface Opening

    private class Ready(val pages: Int, val firstPage: PageSize) : Opening

    private class NotOpened(val end: JobEnd) : Opening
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
        RenderReply(answer { session?.render(page, frame) ?: RenderResult.Ended })

    override fun close() {
        session?.close()
    }

    /**
     * Ce que PdfRenderer lève sur une page hostile la dit impossible à rendre ; la session continue (B6). Une image qui
     * ne s'alloue pas aussi, pour l'heure : la partie C distinguera la page trop grande et le tas épuisé (C1, C4).
     */
    // TooGenericExceptionCaught : ce que lèvent PdfRenderer et l'allocation d'une image, une issue (R-22).
    @Suppress("TooGenericExceptionCaught")
    private inline fun answer(render: () -> RenderResult): RenderResult = try {
        render()
    } catch (expected: Exception) {
        RenderResult.PageUnrenderable
    } catch (expected: OutOfMemoryError) {
        RenderResult.PageUnrenderable
    }
}
