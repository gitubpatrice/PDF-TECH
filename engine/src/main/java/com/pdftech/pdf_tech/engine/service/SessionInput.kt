package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.Admission
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.document.closeQuietly
import com.pdftech.pdf_tech.engine.job.Copying
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.Meter
import com.pdftech.pdf_tech.engine.write.Workspace
import java.nio.channels.FileChannel

/**
 * [read] sur un canal à PdfBox seul, ouvert sur un `dup` de [file], si les plafonds [limits] admettent le fichier
 * ([ToolLimits.admission]) : [read] prend le canal, qu'il ferme sur tout chemin comme `DocumentOpener` le fait, avec la
 * mémoire de travail que l'admission lui accorde dans [workspace]. Si [limits] refusent le fichier, ses refus, le canal
 * fermé ([AdmittedRead.orIfRefused]). [file] reste à la session (D-062, B.4, point 5) : son analyse, sa sonde de
 * chiffrement et sa copie réécrite le lisent ainsi.
 *
 * @throws java.io.IOException les octets du fichier ne se lisent pas, ou le dossier de la mémoire ne s'emploie pas.
 */
internal fun <T> admittedRead(
    file: ParcelFileDescriptor,
    limits: ToolLimits,
    workspace: Workspace,
    checkpoint: () -> Unit,
    read: (FileChannel, PdfMemory) -> T,
): AdmittedRead<T> {
    val channel = ParcelFileDescriptor.AutoCloseInputStream(file.dup()).channel
    var given = false
    try {
        val working = when (val admission = limits.admission(ChannelBytes(channel, ChannelReads(), checkpoint), checkpoint)) {
            is Admission.Refused -> return AdmittedRead.Refused(admission.reasons)
            is Admission.Admitted -> admission.working
        }
        val memory = workspace.memory(working)
        given = true
        return AdmittedRead.Read(read(channel, memory))
    } finally {
        if (!given) channel.close()
    }
}

/** Ce que rend [admittedRead] : ce qu'a lu `read`, ou les refus de l'admission (R-11, tous à la fois). */
internal sealed interface AdmittedRead<out T> {
    class Read<T>(val value: T) : AdmittedRead<T>

    class Refused(val reasons: List<Refusal.TooLarge>) : AdmittedRead<Nothing>
}

/** Ce qu'a lu `read` ([admittedRead]), ou ce que [refused] fait des refus de l'admission. */
internal inline fun <T> AdmittedRead<T>.orIfRefused(refused: (List<Refusal.TooLarge>) -> T): T = when (this) {
    is AdmittedRead.Read -> value
    is AdmittedRead.Refused -> refused(reasons)
}

/** L'entrée d'une session telle que PdfRenderer la lit (D-062, B5.1), ou ce qui la refuse. */
internal sealed interface SessionInput {
    /**
     * Le fichier que PdfRenderer lira ; il est à l'appelant, qui le ferme. [opened] : l'état de l'original à l'ouverture,
     * qu'une appli peut réécrire sous la session (« Précisions de C », C.1, point 4) ; nul pour la copie d'un tube, que la
     * session seule a écrite.
     */
    class Readable(val descriptor: ParcelFileDescriptor, private val opened: FileStamp?) : SessionInput {
        /**
         * L'original a changé depuis l'ouverture ([FileStamp]) : ce qui s'en lirait ne serait plus ce que la session a
         * ouvert. Un état qui ne se lit plus vaut un changement : plus rien ne se vérifie.
         */
        val hasChanged: Boolean
            get() = opened != null && try {
                FileStamp.of(descriptor) != opened
            } catch (expected: InputReadException) {
                true
            }
    }

    /** Les plafonds des sessions refusent l'entrée. */
    class Refused(val reasons: List<Refusal>) : SessionInput

    companion object {
        /** La copie d'un tube ne mesure rien : sa taille n'est pas dite ([InputCopy.copy]). */
        private val NO_METER = Meter { _, _ -> }

        /**
         * L'entrée [given] d'une session ([input]), rendue lisible par PdfRenderer, qui lit par `pread`. Un fichier
         * ordinaire se lit tel que l'appli le donne. Un tube ou une socket (un fournisseur qui n'a pas de fichier à
         * donner) se copie d'abord dans `input/` de [workspace], par la copie des tâches, sous le plafond de taille de
         * [limits], en lisant [cancelled] ; puis il se ferme, et la copie s'ouvre en lecture. Refusée, [given] reste à
         * l'appelant.
         *
         * @throws InputUnavailableException [given] ne se lit pas.
         * @throws JobCancelledException l'ouverture est annulée pendant la copie.
         * @throws java.io.IOException la copie ne s'écrit pas, ou ne se rouvre pas.
         */
        fun of(
            given: ParcelFileDescriptor,
            input: InputRef,
            workspace: Workspace,
            limits: ToolLimits,
            cancelled: () -> Boolean,
        ): SessionInput = try {
            if (InputCopy.isRegularFile(given)) {
                Readable(given, FileStamp.of(given))
            } else {
                copied(given, workspace, limits, cancelled)
            }
        } catch (expected: InputReadException) {
            throw InputUnavailableException(input, InputProblem.READ_FAILED)
        }

        private fun copied(
            given: ParcelFileDescriptor,
            workspace: Workspace,
            limits: ToolLimits,
            cancelled: () -> Boolean,
        ): SessionInput {
            val checkpoint = { if (cancelled()) throw JobCancelledException() }
            return when (val copying = InputCopy.copy(given, workspace, limits, NO_METER, checkpoint)) {
                is Copying.Copied -> {
                    copying.input.close()
                    given.closeQuietly()
                    Readable(InputCopy.openForReading(workspace), opened = null)
                }
                is Copying.TooLarge -> Refused(copying.reasons)
                // La place d'un tube ne se réserve pas : ce refus n'est que d'un fichier ordinaire, qui ne passe pas ici.
                is Copying.NoRoom -> Refused(listOf(Refusal.NotEnoughSpace(copying.missingBytes)))
            }
        }
    }
}
