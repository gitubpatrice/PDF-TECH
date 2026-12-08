package com.pdftech.pdf_tech.engine.service

import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.JobResult
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JobScope
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Une tâche admise par le service : sa demande, la source de ses entrées, son écouteur, le drapeau que lève
 * l'annulation, et où elle en est (en attente de la voie, en cours, finie). C'est aussi le [JobScope] que reçoit
 * l'outil. Elle finit une fois, par la voie ou par une annulation reçue pendant qu'elle attendait ; [forget] est
 * alors appelé.
 */
internal class RunningJob(
    override val id: Long,
    val request: ToolRequest<*>,
    private val inputs: IInputSource,
    private val listener: IJobListener,
    clock: () -> Long,
    private val forget: (RunningJob) -> Unit,
) : JobScope, JobTable.Entry {
    private val cancelled = AtomicBoolean(false)
    private val stage = AtomicReference(Stage.WAITING)
    private val progress = ProgressGate(clock)
    private val opened = ArrayList<ParcelFileDescriptor>()

    @Volatile
    private var clientDeath: IBinder.DeathRecipient? = null

    private enum class Stage { WAITING, RUNNING, ENDED }

    val finished: Boolean get() = stage.get() == Stage.ENDED

    val isCancelled: Boolean get() = cancelled.get()

    /** La voie la prend ; faux si elle a fini en attendant (annulée) : il n'y a plus rien à exécuter. */
    fun begin(): Boolean = stage.compareAndSet(Stage.WAITING, Stage.RUNNING)

    /**
     * Lève le drapeau que lit [checkpoint]. Une tâche qui attend encore la voie finit aussitôt : sinon le chien de
     * garde du client, qui ne voit pas la file, arrêterait `:pdf`, et avec lui la tâche saine qui la précède (§3).
     */
    override fun cancel() {
        cancelled.set(true)
        if (stage.compareAndSet(Stage.WAITING, Stage.ENDED)) report(JobEnd.Cancelled)
    }

    override fun checkpoint() {
        if (cancelled.get()) throw JobCancelledException()
    }

    override fun progress(done: Int, total: Int) {
        if (progress.admit(done, total)) send { listener.progress(done, total) }
    }

    override fun openInput(input: InputRef): ParcelFileDescriptor {
        checkpoint()
        val reply = try {
            inputs.open(input.index)
        } catch (expected: RemoteException) {
            // L'appli morte, son `linkToDeath` annule la tâche ; vivante, l'entrée ne lui est pas parvenue.
            throw InputUnavailableException(input, InputProblem.OPEN_FAILED)
        }
        val descriptor = when (val opening = checkNotNull(reply) { "entrée ${input.index} sans réponse" }.opening) {
            is InputOpening.Opened -> opening.descriptor
            is InputOpening.Unavailable -> throw InputUnavailableException(input, opening.problem)
        }
        opened += descriptor
        check(descriptor.isReadOnly()) { "entrée ${input.index} ouverte en écriture" }
        return descriptor
    }

    /**
     * Fait appeler [onDeath] si le processus de l'appli meurt pendant la tâche (§3) : c'est ainsi que le service le
     * voit, pas à un envoi qui échoue. Faux s'il est déjà mort.
     */
    fun watchClient(onDeath: () -> Unit): Boolean {
        val recipient = IBinder.DeathRecipient(onDeath)
        return try {
            listener.asBinder().linkToDeath(recipient, 0)
            clientDeath = recipient
            true
        } catch (expected: RemoteException) {
            false
        }
    }

    /** Finit la tâche, exécutée par la voie ou refusée avant d'y entrer ; sans effet si elle est déjà finie. */
    fun finish(end: JobEnd) {
        if (stage.getAndSet(Stage.ENDED) != Stage.ENDED) report(end)
    }

    /**
     * Ferme ce que l'outil aurait laissé ouvert, oublie la tâche, et dit [end] à l'appli. Une issue qui ne passe pas
     * chez une appli vivante (trop grosse pour un appel `oneway`) devient `Failed(Internal)` : sans issue, la collecte
     * attendrait toujours, puis son chien de garde arrêterait un `:pdf` sain.
     */
    private fun report(end: JobEnd) {
        clientDeath?.let { listener.asBinder().unlinkToDeath(it, 0) }
        opened.forEach { it.closeQuietly() }
        opened.clear()
        forget(this)
        if (!send { listener.finished(JobResult(end)) } && listener.asBinder().isBinderAlive) {
            send { listener.finished(JobResult(JobEnd.Failed(Failure.Internal))) }
        }
    }

    /**
     * Un envoi à l'appli ; faux s'il a échoué. Qu'il échoue n'annule pas la tâche : l'appli morte, son `linkToDeath`
     * le fait ([watchClient]) ; vivante, une progression perdue est remplacée par la suivante.
     */
    private inline fun send(call: () -> Unit): Boolean = try {
        call()
        true
    } catch (expected: RemoteException) {
        false
    }
}

/**
 * Le mode d'accès du descripteur, lu par le noyau dans `/proc/self/fdinfo` (champ `flags`, en octal) : `fcntl` n'est
 * public qu'à partir de l'API 30, et le moteur tourne dès la 26. Un mode illisible est une erreur, pas un accord.
 */
private fun ParcelFileDescriptor.isReadOnly(): Boolean {
    val flags = File("/proc/self/fdinfo/$fd").useLines { lines ->
        lines.firstOrNull { it.startsWith("flags:") }?.substringAfter(':')?.trim()?.toIntOrNull(radix = 8)
    }
    return checkNotNull(flags) { "mode d'accès illisible" } and OsConstants.O_ACCMODE == OsConstants.O_RDONLY
}

private fun ParcelFileDescriptor.closeQuietly() {
    try {
        close()
    } catch (expected: IOException) {
        // Déjà fermé par l'outil, ou fermeture refusée : il n'y a rien d'autre à en faire.
    }
}
