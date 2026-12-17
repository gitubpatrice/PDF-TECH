package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.Copying
import com.pdftech.pdf_tech.engine.job.InputCopy
import com.pdftech.pdf_tech.engine.job.InputUnavailableException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.job.Meter
import com.pdftech.pdf_tech.engine.write.Workspace

/** L'entrée d'une session telle que PdfRenderer la lit (D-062, B5.1), ou ce qui la refuse. */
internal sealed interface SessionInput {
    /** Le fichier que PdfRenderer lira ; il est à l'appelant, qui le ferme. */
    class Readable(val descriptor: ParcelFileDescriptor) : SessionInput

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
            if (InputCopy.isRegularFile(given)) Readable(given) else copied(given, workspace, limits, cancelled)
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
                    Readable(InputCopy.openForReading(workspace))
                }
                is Copying.TooLarge -> Refused(copying.reasons)
                // La place d'un tube ne se réserve pas : ce refus n'est que d'un fichier ordinaire, qui ne passe pas ici.
                is Copying.NoRoom -> Refused(listOf(Refusal.NotEnoughSpace(copying.missingBytes)))
            }
        }
    }
}
