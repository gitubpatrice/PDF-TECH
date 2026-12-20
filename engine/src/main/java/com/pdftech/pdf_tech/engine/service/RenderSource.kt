package com.pdftech.pdf_tech.engine.service

import android.os.Build
import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.RenderMark
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.document.ChannelBytes
import com.pdftech.pdf_tech.engine.document.ChannelReads
import com.pdftech.pdf_tech.engine.document.EncryptionProbe
import com.pdftech.pdf_tech.engine.document.HiddenRevision
import com.pdftech.pdf_tech.engine.document.HiddenRevisions
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.StructureCheck
import com.pdftech.pdf_tech.engine.document.ToolLimits
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.raster.RasterOpening
import com.pdftech.pdf_tech.engine.write.Workspace
import java.io.IOException
import java.nio.channels.FileChannel
import kotlin.concurrent.withLock

/**
 * Ce que PdfRenderer lit d'une session, et son ouverture (D-062, B5.3 et B.5), sur le fil de la session, une fois
 * l'entrée lue.
 *
 * Le choix d'abord ([RenderChoice], B.5 point 1), sur la chaîne des références croisées de l'entrée : la sonde d'un
 * fichier qui nomme un chiffrement ([SessionRules.prober], point 2), en tête de la voie « outil » ([PriorityTask],
 * point 4), sous l'admission des plafonds de la session, sans celui des chiffrés : elle ne charge aucun flux
 * ([ToolLimits.withoutStreams]) ; là où PdfRenderer en a le défaut ([HiddenRevisions.AFFECTED_APIS]), la détection
 * d'une révision cachée (point 3), sur ce fil, sous les plafonds de la session.
 * Une passe qui ne lit pas le fichier ne conclut rien : PdfRenderer en juge, comme avant B.5. Puis PdfRenderer, sous le
 * verrou de rendu et sous la marque de l'ouverture (A3), sur une copie du descripteur (B5.3) : il ferme le sien, et
 * PdfBox lira l'autre (B.4).
 *
 * [cancelled] dit l'ouverture annulée ; [cancel] relaie l'annulation à la sonde en file, qui finit sans tourner.
 */
internal class RenderSource(
    private val request: SessionRequest,
    private val rules: SessionRules,
    private val cancelled: () -> Boolean,
) {
    // Un mot de passe vide n'en est pas un : PdfRenderer le prend pour aucun, où PdfBox l'essaierait en propriétaire.
    private val password = request.password?.takeIf { it.text.isNotEmpty() }

    // La tâche de la voie « outil » qu'attend l'ouverture : écrite sur le fil de la session, lue par [cancel].
    @Volatile
    private var pending: PriorityTask<*>? = null

    /** L'ouverture est annulée : la sonde en file finit sans tourner ; en cours, son point d'annulation la hâte. */
    fun cancel() {
        pending?.cancel()
    }

    /**
     * L'ouverture par PdfRenderer de ce que la session montre de [file], dans [workspace], ou la fin qui l'en empêche ;
     * [file] reste à la session.
     */
    fun opened(file: ParcelFileDescriptor, workspace: Workspace): ServedOpening = when (val choice = chosen(file, workspace)) {
        is RenderChoice.Refused -> ServedOpening.NotOpened(JobEnd.Refused(listOf(choice.reason)))
        is RenderChoice.Original -> rendered(file, workspace, choice)
        // La copie réécrite vient avec B.5.3 : d'ici là, elle ne se fait jamais, et un chiffré qu'elle seule montrerait
        // demande son mot de passe, comme avant B.5.
        is RenderChoice.Rewritten -> choice.otherwise?.let { rendered(file, workspace, it) }
            ?: ServedOpening.NotOpened(JobEnd.Refused(listOf(Refusal.PasswordRequired)))
    }

    /** Le choix pour [file] (point 1). */
    private fun chosen(file: ParcelFileDescriptor, workspace: Workspace): RenderChoice {
        val affected = Build.VERSION.SDK_INT in HiddenRevisions.AFFECTED_APIS
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(file.dup()).channel.use { channel ->
                val bytes = ChannelBytes(channel, ChannelReads(), ::checkpoint)
                val chain = StructureCheck.chain(bytes)
                val encryption = if (StructureCheck.namesEncryption(bytes, chain)) probed(file, workspace) else null
                val judged = affected && encryption !is EncryptionProbe.Refused
                val revision = if (judged) rules.inputLimits.hiddenRevision(bytes, chain, ::checkpoint) else HiddenRevision.NONE
                RenderChoice.of(encryption, password, revision, rules.raster.takesPassword)
            }
        } catch (expected: IOException) {
            // Une lecture qui échoue, ou une mémoire de travail qui manque à la sonde : rien ne se conclut.
            val revision = if (affected) HiddenRevision.UNKNOWN else HiddenRevision.NONE
            RenderChoice.of(EncryptionProbe.Unread, password, revision, rules.raster.takesPassword)
        }
    }

    /** La sonde de [file] (point 2), en tête de la voie « outil », attendue jusqu'à sa fin. */
    private fun probed(file: ParcelFileDescriptor, workspace: Workspace): EncryptionProbe {
        val task = PriorityTask {
            admittedRead(file, rules.inputLimits.withoutStreams(), workspace, ::checkpoint) { channel, memory ->
                rules.prober.probe(channel, password, memory, ::checkpoint)
            }.orIfRefused { EncryptionProbe.Unread }
        }
        pending = task
        // Une annulation venue avant que [pending] la montre à [cancel] : la sonde finit en file, sans tourner.
        if (cancelled()) task.cancel()
        task.submit()
        return try {
            task.await()
        } finally {
            pending = null
        }
    }

    /** PdfRenderer sur une copie du descripteur [file], comme [shown] le veut. */
    private fun rendered(file: ParcelFileDescriptor, workspace: Workspace, shown: RenderChoice.Original): ServedOpening {
        // Une annulation venue pendant la sonde, passé son dernier point d'annulation, ne va pas jusqu'à PdfRenderer.
        checkpoint()
        val copy = file.dup()
        var kept = false
        try {
            return EngineRuntime.renderLock.withLock {
                val mark = RenderMark(workspace.directory)
                when (val opened = mark.around(RenderMark.OPENING) { rules.raster.open(copy, shown.password) }) {
                    is RasterOpening.Opened -> {
                        kept = true
                        ServedOpening.Ready(opened.document, opened.firstPage, mark, file, workspace, shown.hidesRevisions)
                    }
                    // La sonde n'a pas conclu : le mot de passe donné ne l'ouvre pas, ou il en faut un (point 1).
                    RasterOpening.Encrypted ->
                        refused(if (password != null) Refusal.WrongPassword else Refusal.PasswordRequired)
                    RasterOpening.Unreadable -> refused(Refusal.Unreadable)
                    RasterOpening.Lost -> ServedOpening.NotOpened(JobEnd.Failed(Failure.EngineStopped))
                }
            }
        } finally {
            if (!kept) copy.closeQuietly()
        }
    }

    /** Refusé par PdfRenderer pour [reason] : sous Android 8, ce refus le perd pour le processus (B6). */
    private fun refused(reason: Refusal) =
        ServedOpening.NotOpened(JobEnd.Refused(listOf(reason)), rules.raster.isSpoiled)

    private fun checkpoint() {
        if (cancelled()) throw JobCancelledException()
    }
}

/**
 * La sonde de chiffrement d'une session, que les règles choisissent ([SessionRules.prober]) : celle de
 * `DocumentOpener` en production, une sonde qui bloque dans les tests (D-062, B.5, point 8). Comme elle, elle prend
 * [channel], et le ferme.
 */
internal fun interface EncryptionProber {
    fun probe(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): EncryptionProbe
}
