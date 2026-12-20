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
import com.pdftech.pdf_tech.engine.service.RenderChoice.Original
import com.pdftech.pdf_tech.engine.service.RenderChoice.Rewrite
import com.pdftech.pdf_tech.engine.write.Workspace
import java.io.IOException
import java.nio.channels.FileChannel
import kotlin.concurrent.withLock

/**
 * Ce que PdfRenderer lit d'une session, et son ouverture (D-062, B5.3, B.5 et B.5.3), sur le fil de la session, une
 * fois l'entrée lue.
 *
 * Le choix d'abord ([RenderChoice]), sur la chaîne des références croisées de l'entrée : la sonde d'un fichier qui
 * nomme un chiffrement ([SessionRules.prober], B.5, point 2), sous l'admission des plafonds de la session, sans celui des
 * chiffrés : elle ne charge aucun flux ([ToolLimits.withoutStreams]) ; là où PdfRenderer en a le défaut
 * ([HiddenRevisions.AFFECTED_APIS]), la détection d'une révision cachée (point 3), sur ce fil, sous les plafonds de la
 * session. Une passe qui ne lit pas le fichier ne conclut rien : PdfRenderer en juge, comme avant B.5.
 *
 * Puis ce que le choix montre : l'original, ou la copie réécrite par PdfBox ([RewrittenCopy]), avec son secours ou son
 * repli. La sonde et la copie sont des tâches de session en tête de la voie « outil » ([PriorityTask], B.5, point 4) ;
 * l'ouverture tient la voie de la première à sa fin (B.5.3, point 3) : aucune tâche d'outil n'y commence entre elles.
 * PdfRenderer ouvre, sous le verrou de rendu et sous la marque de l'ouverture (A3), un `dup` de ce qu'il lit (B5.3),
 * qu'il ferme lui-même : l'original, que la session garde et que PdfBox analysera (B.4), ou la copie, dont la session
 * ferme son descripteur dès qu'il a répondu (B.5.3, point 5).
 *
 * [cancelled] dit l'ouverture annulée ; [cancel] relaie l'annulation à la tâche en file, qui finit sans tourner.
 */
internal class RenderSource(
    private val request: SessionRequest,
    private val rules: SessionRules,
    private val cancelled: () -> Boolean,
) {
    // Un mot de passe vide n'en est pas un : PdfRenderer le prend pour aucun, où PdfBox l'essaierait en propriétaire.
    private val password = request.password?.takeIf { it.text.isNotEmpty() }

    private val lane = OpeningLane(cancelled)

    /** L'ouverture est annulée : la tâche en file finit sans tourner ; en cours, son point d'annulation la hâte. */
    fun cancel() = lane.cancel()

    /**
     * L'ouverture par PdfRenderer de ce que la session montre de [file], dans [workspace], ou la fin qui l'en empêche ;
     * [file] reste à la session. La voie, si l'ouverture l'a tenue, est rendue au retour, sur tout chemin.
     */
    fun opened(file: ParcelFileDescriptor, workspace: Workspace): ServedOpening = try {
        when (val choice = chosen(file, workspace)) {
            is RenderChoice.Refused -> ServedOpening.NotOpened(JobEnd.Refused(listOf(choice.reason)))
            is Original -> original(file, workspace, choice)
            is RenderChoice.Rewritten -> rewritten(file, workspace, choice.copy, choice.otherwise)
        }
    } finally {
        lane.close()
    }

    /** Le choix pour [file] (B.5, point 1) : ce que disent la sonde et la détection, ou rien de conclu. */
    private fun chosen(file: ParcelFileDescriptor, workspace: Workspace): RenderChoice {
        val affected = Build.VERSION.SDK_INT in HiddenRevisions.AFFECTED_APIS
        val (encryption, revision) = try {
            ParcelFileDescriptor.AutoCloseInputStream(file.dup()).channel.use { channel ->
                val bytes = ChannelBytes(channel, ChannelReads(), ::checkpoint)
                val chain = StructureCheck.chain(bytes)
                val encryption = if (StructureCheck.namesEncryption(bytes, chain)) probed(file, workspace) else null
                val judged = affected && encryption !is EncryptionProbe.Refused
                encryption to if (judged) rules.inputLimits.hiddenRevision(bytes, chain, ::checkpoint) else HiddenRevision.NONE
            }
        } catch (expected: IOException) {
            // Une lecture qui échoue, ou une mémoire de travail qui manque à la sonde : rien ne se conclut.
            EncryptionProbe.Unread to if (affected) HiddenRevision.UNKNOWN else HiddenRevision.NONE
        }
        return RenderChoice.of(encryption, password, revision, rules.raster.takesPassword, rules.raster.refusalSpoils)
    }

    /** La sonde de [file] (B.5, point 2), sur la voie. */
    private fun probed(file: ParcelFileDescriptor, workspace: Workspace): EncryptionProbe = lane.run {
        admittedRead(file, rules.inputLimits.withoutStreams(), workspace, ::checkpoint) { channel, memory ->
            rules.prober.probe(channel, password, memory, ::checkpoint)
        }.orIfRefused { EncryptionProbe.Unread }
    }

    /**
     * PdfRenderer sur l'original, comme [shown] le veut. S'il le refuse sans se perdre, la copie de secours, si [shown]
     * en a une ; elle n'a pas de repli : l'original a déjà été refusé, et la session dit la fin de la copie.
     */
    private fun original(file: ParcelFileDescriptor, workspace: Workspace, shown: Original): ServedOpening {
        val answer = answered(file, shown.password, workspace)
        val rescue = shown.rescue
        return when (val opening = answer.opening) {
            is RasterOpening.Opened -> answer.ready(opening, file, workspace, shown.hidesRevisions)
            RasterOpening.Encrypted, RasterOpening.Unreadable ->
                if (rescue != null && !answer.spoiled) {
                    rewritten(file, workspace, rescue, otherwise = null)
                } else {
                    answer.refused(password, shown.password)
                }
            RasterOpening.Lost -> lost
        }
    }

    /**
     * La copie [copy] (B.5.3, point 4), sur la voie, puis PdfRenderer sur elle ; si elle ne se fait pas, [otherwise], ou
     * la fin qui l'en empêche.
     */
    private fun rewritten(file: ParcelFileDescriptor, workspace: Workspace, copy: Rewrite, otherwise: Original?): ServedOpening =
        when (val made = lane.run { RewrittenCopy(rules, workspace, request.input, ::checkpoint).of(file, copy.password) }) {
            is RewrittenCopy.Made.NotMade -> otherwise?.let { original(file, workspace, it) } ?: ServedOpening.NotOpened(made.end)
            is RewrittenCopy.Made.Written -> shownCopy(file, workspace, made.reader, otherwise)
        }

    /**
     * PdfRenderer sur la copie écrite [reader], que la session ferme dès qu'il a répondu : seul PdfRenderer la tient
     * alors (B8). S'il la refuse sans se perdre, [otherwise] ; sinon, illisible.
     */
    private fun shownCopy(
        file: ParcelFileDescriptor,
        workspace: Workspace,
        reader: ParcelFileDescriptor,
        otherwise: Original?,
    ): ServedOpening {
        val answer = reader.use { answered(it, password = null, workspace) }
        return when (val opening = answer.opening) {
            // La copie montre la dernière révision de chaque page, sous la forme standard (B.5, point 5).
            is RasterOpening.Opened -> answer.ready(opening, file, workspace, hidesRevisions = false)
            RasterOpening.Encrypted, RasterOpening.Unreadable ->
                if (otherwise != null && !answer.spoiled) {
                    original(file, workspace, otherwise)
                } else {
                    ServedOpening.NotOpened(JobEnd.Refused(listOf(Refusal.Unreadable)), answer.spoiled)
                }
            RasterOpening.Lost -> lost
        }
    }

    /**
     * PdfRenderer sur un `dup` de [source], avec [password], sous le verrou de rendu et sous la marque de l'ouverture
     * (A3) : ouvert, le document tient ce `dup` ; sinon il se ferme ici. L'annulation se relit une fois le verrou pris
     * (B.5.3, point 5) : son attente peut être longue, et un PdfRenderer ouvert pour rien sous Android 8 pourrait s'y
     * perdre.
     */
    private fun answered(source: ParcelFileDescriptor, password: Password?, workspace: Workspace): Answer {
        val given = source.dup()
        var kept = false
        try {
            return EngineRuntime.renderLock.withLock {
                checkpoint()
                val mark = RenderMark(workspace.directory)
                val opening = mark.around(RenderMark.OPENING) { rules.raster.open(given, password) }
                kept = opening is RasterOpening.Opened
                Answer(opening, mark, rules.raster.isSpoiled)
            }
        } finally {
            if (!kept) given.closeQuietly()
        }
    }

    private fun checkpoint() {
        if (cancelled()) throw JobCancelledException()
    }

    /** Ce que PdfRenderer a répondu ([opening]), sous [mark] ; [spoiled] : il est perdu, lu sous le verrou après lui (B6). */
    private class Answer(val opening: RasterOpening, val mark: RenderMark, val spoiled: Boolean) {
        /** La session prête sur le document [opened], qui montre [file], analysé dans [workspace]. */
        fun ready(opened: RasterOpening.Opened, file: ParcelFileDescriptor, workspace: Workspace, hidesRevisions: Boolean) =
            ServedOpening.Ready(opened.document, opened.firstPage, mark, file, workspace, hidesRevisions)

        /**
         * Le refus de l'original demandé avec [asked], donné à PdfRenderer avec [given] (nul avant l'API 35) : sous
         * Android 8, il perd PdfRenderer pour le processus ([spoiled], B6). La sonde n'a pas conclu (B.5, point 1) :
         * le mot de passe que PdfRenderer a reçu ne l'ouvre pas, ou il en faut un. Un mot de passe qu'il n'a pas reçu
         * n'est pas dit faux : rien sur cet appareil ne l'essaie, et le redemander ne montrerait rien (B.5.4.3).
         */
        fun refused(asked: Password?, given: Password?): ServedOpening {
            val reason = when {
                opening != RasterOpening.Encrypted -> Refusal.Unreadable
                given != null -> Refusal.WrongPassword
                asked != null -> Refusal.Unreadable
                else -> Refusal.PasswordRequired
            }
            return ServedOpening.NotOpened(JobEnd.Refused(listOf(reason)), spoiled)
        }
    }

    private companion object {
        /** PdfRenderer perdu par une autre session (B6) : le fichier n'y est pour rien. */
        val lost = ServedOpening.NotOpened(JobEnd.Failed(Failure.EngineStopped))
    }
}

/**
 * Les tâches d'une ouverture sur la voie « outil » (D-062, B.5, point 4 ; B.5.3, point 3), sur le fil de la session :
 * chacune en tête de la voie, attendue jusqu'à sa fin ([run]) ; la voie tenue dès la première ([ToolThread.hold]),
 * jusqu'à [close], qui la rend. Aucune tâche d'outil n'y commence entre la sonde et la copie, ni entre la sonde et la
 * copie de secours. [cancel] finit la tâche en file sans qu'elle tourne ; en cours, [cancelled] la hâte.
 */
private class OpeningLane(private val cancelled: () -> Boolean) : AutoCloseable {
    // La tâche qu'attend l'ouverture : écrite sur le fil de la session, lue par [cancel].
    @Volatile
    private var pending: PriorityTask<*>? = null

    private var held: AutoCloseable? = null

    fun cancel() {
        pending?.cancel()
    }

    /** [work] en tête de la voie, attendu jusqu'à sa fin, la voie tenue dès lors. */
    fun <T> run(work: () -> T): T {
        if (held == null) held = EngineRuntime.toolThread.hold()
        val task = PriorityTask(work)
        pending = task
        // Une annulation venue avant que [pending] la montre à [cancel] : la tâche finit en file, sans tourner.
        if (cancelled()) task.cancel()
        task.submit()
        return try {
            task.await()
        } finally {
            pending = null
        }
    }

    /** Rend la voie, si l'ouverture l'a tenue. */
    override fun close() {
        held?.close()
        held = null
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
