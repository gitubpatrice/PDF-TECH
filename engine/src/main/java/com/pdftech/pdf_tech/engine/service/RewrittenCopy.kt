package com.pdftech.pdf_tech.engine.service

import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.OpenedDocument
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.document.closeQuietly
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.write.BoundedOutput
import com.pdftech.pdf_tech.engine.write.FullWriter
import com.pdftech.pdf_tech.engine.write.ViewCopy
import com.pdftech.pdf_tech.engine.write.Workspace
import com.pdftech.pdf_tech.engine.write.WrittenSize

/**
 * La copie réécrite d'une session de la visionneuse (D-062, B.5.3, point 4) : le document de l'entrée tel que PdfBox
 * le lit, enregistré en entier, en clair, dans une copie sans nom ([ViewCopy]) que PdfRenderer lira. Elle montre la
 * dernière révision de chaque page, et un chiffré que PdfRenderer ne lit pas (B.5.3, point 1). C'est un travail de
 * session sur la voie « outil » : [RenderSource] l'y met et l'attend, comme la sonde.
 *
 * Ses phases, sous les plafonds des sessions de [rules] et le point d'annulation [checkpoint] :
 * - l'admission, flux compris, car PdfBox va tout lire ([admittedRead]) ;
 * - l'ouverture par [SessionRules.pdfBox], avec ce qui a ouvert le fichier à la sonde ;
 * - sous [OpenedDocument.checked] : le plafond des pages ; la borne de ce qu'elle écrira ([WrittenSize.ofFullSave],
 *   sans chiffrement), sous son plafond (`REWRITTEN_BYTES`) ; la place ([Workspace.makeRoom]) ; puis l'écriture, toute
 *   sécurité retirée, par [FullWriter], dans la copie, sous cette borne ([BoundedOutput]).
 *
 * Sur tout chemin, à sa fin : le document fermé, le débordement de PdfBox effacé ([Workspace.clearScratch] : les flux
 * d'un chiffré y sont en clair, point 6), le descripteur d'écriture fermé. Le descripteur en lecture ne survit qu'à une
 * copie écrite ([Made.Written]), à l'appelant.
 */
internal class RewrittenCopy(
    private val rules: SessionRules,
    private val workspace: Workspace,
    private val input: InputRef,
    private val checkpoint: () -> Unit,
) {
    private val limits = rules.limits.input

    // La copie, une fois créée : son lecteur passe à l'appelant si elle est écrite ; le reste se ferme à la fin.
    private var copy: ViewCopy? = null

    /**
     * La copie de [file], ouvert par PdfBox avec [password], ou la fin qui l'en empêche ; [file] reste à la session.
     *
     * @throws JobCancelledException l'ouverture est annulée.
     * @throws OutOfMemoryError le tas est épuisé, sous cette forme ou sous une autre (`meansOutOfMemory`).
     * @throws ExhaustedEngineException le processus est épuisé.
     */
    fun of(file: ParcelFileDescriptor, password: Password?): Made {
        var made: Made? = null
        try {
            val end = ended {
                admittedRead(file, limits, workspace, checkpoint) { channel, memory ->
                    written(rules.pdfBox.open(channel, password, memory, checkpoint))
                }.orIfRefused { reasons -> JobEnd.Refused(reasons) }
            }
            made = if (end == null) Made.Written(checkNotNull(copy).reader) else Made.NotMade(end)
            return made
        } finally {
            // Les descripteurs d'abord : vider `scratch/` alloue, et un tas épuisé y sauterait leur fermeture. `save` ferme
            // déjà l'écriture dès qu'il a pris la sortie ; ceci couvre ce qui lèverait avant lui (aucun test ne l'atteint).
            copy?.writer?.closeQuietly()
            if (made !is Made.Written) copy?.reader?.closeQuietly()
            workspace.clearScratch()
        }
    }

    /** La copie écrite (nul) depuis ce qu'a donné l'ouverture, ou ce qui l'en empêche ; le document fermé au retour. */
    private fun written(opening: Opening): JobEnd? = when (opening) {
        is Opening.Refused -> JobEnd.Refused(listOf(opening.reason))
        is Opening.Opened -> opening.document.use { document -> document.checked { bounded(document) } }
    }

    /** Ses pages sous leur plafond, puis ce qu'elle écrira au plus, mesuré document ouvert. */
    private fun bounded(document: OpenedDocument): JobEnd? {
        val pages = limits.pages.refusal(document.facts.pages.toLong())
        return if (pages != null) JobEnd.Refused(listOf(pages)) else roomed(document, measured(document))
    }

    /** Ce que `COSWriter` écrira du document, sans chiffrement : la borne de la copie, mesurée jusqu'à son plafond. */
    private fun measured(document: OpenedDocument): Long =
        WrittenSize.ofFullSave(document.document.document, encrypts = false, limits.rewrittenBytes.ceiling, checkpoint).bytes

    /** [bytes] sous le plafond de la copie, puis la place qu'il leur faut, faite ; puis l'écriture. */
    private fun roomed(document: OpenedDocument, bytes: Long): JobEnd? {
        val tooLarge = limits.rewrittenBytes.refusal(bytes)
        val missing = if (tooLarge == null) workspace.makeRoom(bytes) else 0
        return when {
            tooLarge != null -> JobEnd.Refused(listOf(tooLarge))
            missing > 0 -> JobEnd.Refused(listOf(Refusal.NotEnoughSpace(missing)))
            else -> {
                write(document, bytes)
                null
            }
        }
    }

    /**
     * Le document en entier, toute sécurité retirée, dans une copie sans nom, en au plus [bytes] octets. `FullWriter`
     * ferme la sortie, et avec elle le descripteur d'écriture.
     */
    private fun write(document: OpenedDocument, bytes: Long) {
        val created = workspace.viewCopy().also { copy = it }
        document.document.isAllSecurityToBeRemoved = true
        val output = ParcelFileDescriptor.AutoCloseOutputStream(created.writer)
        FullWriter.write(document.document, BoundedOutput.buffered(output, bytes, checkpoint)) {}
    }

    /**
     * Ce que rend [copy], ou la fin de la copie que dit ce qu'elle a levé : ses deux cas propres, ceux de
     * `DocumentTask` (la mémoire de travail à son plafond, une entrée qui ne se lit plus), puis la liste fermée de R-22
     * ([endOf]). Ce qui finit l'ouverture elle-même n'est pas une fin de la copie, et repart tel quel : l'annulation, le
     * tas épuisé, le processus épuisé, et ce qui ne se rattrape pas.
     */
    // TooGenericExceptionCaught : les exceptions des bibliothèques sur un fichier hostile, toutes une issue (R-22).
    @Suppress("TooGenericExceptionCaught")
    private inline fun ended(copy: () -> JobEnd?): JobEnd? = try {
        copy()
    } catch (exceeded: TooLargeException) {
        JobEnd.Refused(listOf(exceeded.exceeded))
    } catch (expected: InputReadException) {
        JobEnd.Failed(Failure.InputUnavailable(input, InputProblem.READ_FAILED))
    } catch (thrown: Throwable) {
        endOf(thrown)?.takeUnless { it.endsTheOpening } ?: throw thrown
    }

    /** Ce que rend la copie. */
    sealed interface Made {
        /** Écrite : [reader], la copie en lecture seule, à l'appelant, qui le ferme. */
        class Written(val reader: ParcelFileDescriptor) : Made

        /** Pas faite, pour [end] : un refus ou un échec, jamais ce qui finit l'ouverture. */
        class NotMade(val end: JobEnd) : Made
    }

    private companion object {
        /** L'annulation, le tas épuisé, le processus épuisé : la fin de l'ouverture, pas de sa copie (B.5.3, point 4). */
        val JobEnd.endsTheOpening: Boolean
            get() = this == JobEnd.Cancelled || exhaustsEngine || this == JobEnd.Failed(Failure.EngineStopped)
    }
}
