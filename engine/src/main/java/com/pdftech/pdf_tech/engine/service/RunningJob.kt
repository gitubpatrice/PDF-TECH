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
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.JobScope
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Une tâche admise par le service : sa demande, la source de ses entrées, son écouteur, et le drapeau que lève
 * l'annulation. C'est aussi le [JobScope] que reçoit l'outil.
 */
internal class RunningJob(
    override val id: Long,
    val request: ToolRequest<*>,
    private val inputs: IInputSource,
    private val listener: IJobListener,
    clock: () -> Long,
) : JobScope, JobTable.Entry {
    private val cancelled = AtomicBoolean(false)
    private val progress = ProgressGate(clock)
    private val opened = ArrayList<ParcelFileDescriptor>()
    private var clientDeath: IBinder.DeathRecipient? = null

    @Volatile
    var finished: Boolean = false
        private set

    val isCancelled: Boolean get() = cancelled.get()

    override fun cancel() = cancelled.set(true)

    override fun checkpoint() {
        if (cancelled.get()) throw JobCancelledException()
    }

    override fun progress(done: Int, total: Int) {
        if (progress.admit(done, total)) send { listener.progress(done, total) }
    }

    override fun openInput(input: InputRef): ParcelFileDescriptor {
        checkpoint()
        val reply = try {
            checkNotNull(inputs.open(input.index)) { "entrée ${input.index} sans réponse" }
        } catch (expected: RemoteException) {
            // L'appli est morte : personne n'attend plus cette tâche.
            cancel()
            throw JobCancelledException()
        }
        val descriptor = when (val opening = reply.opening) {
            is InputOpening.Opened -> opening.descriptor
            is InputOpening.Unavailable -> throw InputUnavailableException(input, opening.problem)
        }
        opened += descriptor
        check(isReadOnly(descriptor)) { "entrée ${input.index} ouverte en écriture" }
        return descriptor
    }

    /**
     * Fait appeler [onDeath] si le processus de l'appli meurt pendant la tâche (§3) : sans cela, le service ne le
     * verrait qu'au premier envoi qui échoue. Faux s'il est déjà mort.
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

    /** Dit [end] à l'appli, après avoir fermé ce que l'outil aurait laissé ouvert. */
    fun finish(end: JobEnd) {
        clientDeath?.let { listener.asBinder().unlinkToDeath(it, 0) }
        opened.forEach(::closeQuietly)
        opened.clear()
        finished = true
        send { listener.finished(JobResult(end)) }
    }

    /** Un envoi à l'appli. S'il échoue, elle est morte : la tâche s'annule, personne ne l'attend plus. */
    private inline fun send(call: () -> Unit) {
        try {
            call()
        } catch (expected: RemoteException) {
            cancel()
        }
    }

    /**
     * Le mode d'accès du descripteur, lu par le noyau dans `/proc/self/fdinfo` (champ `flags`, en octal) : `fcntl` n'est
     * public qu'à partir de l'API 30, et le moteur tourne dès la 26. Un mode illisible est une erreur, pas un accord.
     */
    private fun isReadOnly(descriptor: ParcelFileDescriptor): Boolean {
        val flags = File("/proc/self/fdinfo/${descriptor.fd}").useLines { lines ->
            lines.firstOrNull { it.startsWith("flags:") }?.substringAfter(':')?.trim()?.toIntOrNull(radix = 8)
        }
        return checkNotNull(flags) { "mode d'accès illisible" } and OsConstants.O_ACCMODE == OsConstants.O_RDONLY
    }

    private fun closeQuietly(descriptor: ParcelFileDescriptor) {
        try {
            descriptor.close()
        } catch (expected: IOException) {
            // Déjà fermé par l'outil, ou fermeture refusée : il n'y a rien d'autre à en faire.
        }
    }
}
