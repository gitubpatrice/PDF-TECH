package com.pdftech.pdf_tech.engine.service

import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.JobEnd
import com.pdftech.pdf_tech.engine.client.SessionRequest
import com.pdftech.pdf_tech.engine.client.SessionTaskEnd
import com.pdftech.pdf_tech.engine.client.exhaustsEngine
import com.pdftech.pdf_tech.engine.client.wire
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.document.CheckpointSlot
import com.pdftech.pdf_tech.engine.document.DocumentFacts
import com.pdftech.pdf_tech.engine.document.DocumentOpener
import com.pdftech.pdf_tech.engine.document.InputReadException
import com.pdftech.pdf_tech.engine.document.Opening
import com.pdftech.pdf_tech.engine.document.PdfBoxCaches
import com.pdftech.pdf_tech.engine.document.PdfMemory
import com.pdftech.pdf_tech.engine.document.TooLargeException
import com.pdftech.pdf_tech.engine.job.JobCancelledException
import com.pdftech.pdf_tech.engine.write.Workspace
import java.nio.channels.FileChannel

/**
 * L'analyse d'une session (D-062, B.4), sur le fil de la session, une fois `opened` envoyé : la première page se montre
 * sans l'attendre, et un rendu pendant l'analyse est servi, car elle ne prend jamais le verrou de rendu (point 1). Son
 * issue, `analysed` ou `renderOnly`, part une fois vers [listener], et seulement si la session est encore ouverte
 * ([open]) : fermée, sa libération suit sur le même fil, et `released` reste le dernier appel.
 *
 * Pas demandée, la session est aussitôt `RenderOnly(NOT_ASKED)`, sans rien lire du document (point 2). Demandée, PdfBox ouvre le
 * document sous les plafonds de l'analyse ([limits], point 4), par l'ouverture unique, sur un `dup` du descripteur de
 * la session (point 5), et sous un point d'annulation redirigeable qui lève dès que la session n'est plus ouverte
 * (point 7). Ses pages, régulières et aussi nombreuses que celles de PdfRenderer, se relient à ses rangs (point 8).
 *
 * Avant toute lecture de PdfBox, elle prend la place analysée du processus ([AnalysedPlace], point 3), dont elle est
 * le tenant : prise par une autre session ouverte, `PLACE_TAKEN` ; par une session qui se ferme, attendue au plus
 * l'attente d'une place ([SessionRules.placeWaitMillis]).
 *
 * Analysé, le document reste ouvert, et la place tenue, jusqu'à la libération ([close]) ; sinon, l'un et l'autre se
 * rendent avant l'issue. Le tas épuisé pendant l'analyse épuise le processus ([exhausted], vrai au premier épuisement) :
 * à la place de l'issue, le client l'apprend (`exhausted`), arrête `:pdf` (point 10), et la session finit
 * `OutOfMemory` (C.1, point 3). Après un premier épuisement, par une tâche ou une autre session, rien n'est dit : le
 * client arrête déjà `:pdf`, et la session finit `EngineStopped` ; pour la même raison, une analyse n'y commence pas.
 *
 * L'original changé depuis l'ouverture, avant que PdfBox le lise ou avant l'issue, perd la session ([originalChanged]) à
 * la place de l'issue (C.1, point 4) : elle serait fausse, un refus compris, et elle est définitive. Pas analysée, la
 * session le vérifie aussi : la copie réécrite qu'elle montre a pu se lire pendant le changement.
 */
internal class SessionAnalysis(
    private val request: SessionRequest,
    private val rules: SessionRules,
    private val listener: ISessionListener,
    private val open: () -> Boolean,
    private val originalChanged: () -> Unit,
    private val exhausted: () -> Boolean,
) : AnalysedPlace.Holder {
    private val limits = rules.limits.analysis
    private val slot = CheckpointSlot()

    // Le document de PdfBox, tenu jusqu'à la libération quand il est analysé ; lu et écrit sur le seul fil de la session.
    private var document: AnalysedDocument? = null

    /** Sa session n'est plus ouverte : elle rend la place analysée à sa libération. */
    override val leaving: Boolean get() = !open()

    /** L'analyse du document de [file], que PdfRenderer a ouvert en [rasterPages] rangs, dans [workspace]. */
    fun run(file: SessionInput.Readable, workspace: Workspace, rasterPages: Int) {
        val end = endOf(file, workspace, rasterPages)
        // Avant de rendre la place : la session qui l'attend ne commence pas son analyse dans un processus épuisé.
        val exhaustsFirst = end == AnalysisEnd.Exhausted && exhausted()
        if (end != AnalysisEnd.Analysed) close()
        when (end) {
            // Une issue ne se dit qu'à une session encore ouverte.
            AnalysisEnd.Analysed -> if (open()) sent { listener.analysed() }
            is AnalysisEnd.RenderOnly -> if (open()) sent { listener.renderOnly(end.reason.wire) }
            AnalysisEnd.Cancelled -> Unit
            // Dit même à une session fermée : le client arrête un `:pdf` épuisé (point 10).
            AnalysisEnd.Exhausted -> if (exhaustsFirst) sent { listener.exhausted() }
            AnalysisEnd.OriginalChanged -> originalChanged()
        }
    }

    /**
     * Ferme le document de PdfBox, s'il est ouvert, et rend la place analysée, si elle la tient : sur une issue autre
     * qu'`Analysed`, et à la libération. La fermeture passe sous une opération à elle, au point vide : elle ne lit
     * rien du fichier, mais une libération ne doit jamais lever.
     */
    fun close() {
        document?.let { held ->
            document = null
            slot.during(NOTHING_TO_CANCEL) { held.close() }
        }
        // Ce que son document a laissé à PdfBox s'oublie entre deux tâches d'outil (C.3.2).
        if (EngineRuntime.analysedPlace.give(this)) EngineRuntime.toolThread.execute(PdfBoxCaches::clear)
    }

    /**
     * Un pas de [work], une tâche de la session ([SessionTasks]), sur son fil, le document analysé lu sous [checkpoint]. Sans
     * document analysé, ou dans un processus épuisé, il n'y a rien à lire ; l'original changé perd la session (C.1, point 4).
     * Le tas que le pas épuise épuise le processus, comme dans l'analyse. Ce qu'il laisse à PdfBox s'oublie aussitôt : sans
     * outil, rien d'autre ne le viderait.
     */
    fun step(work: SessionWork, checkpoint: () -> Unit): SessionStep {
        val held = document
        return when {
            held == null || EngineRuntime.isExhausted -> unavailable
            held.hasChanged -> unavailable.also { originalChanged() }
            else -> try {
                endingIn(::stepEnded) { slot.during(checkpoint) { work.next(held, checkpoint) } }
            } finally {
                PdfBoxCaches.clear()
            }
        }
    }

    /** Un pas que [end] a fait finir avant son terme ; le tas épuisé, au premier épuisement, se dit au client. */
    private fun stepEnded(end: JobEnd): SessionStep {
        if (end.exhaustsEngine && exhausted()) sent { listener.exhausted() }
        return SessionStep.Ended(sessionTaskEndOf(end))
    }

    /**
     * L'issue de [file], s'il est resté l'original de l'ouverture (C.1, point 4) : changé, PdfBox ne le lit pas ; changé
     * depuis, son issue ne vaut rien. L'annulation et le tas épuisé restent les leurs : la session se ferme, ou `:pdf`
     * s'arrête.
     */
    private fun endOf(file: SessionInput.Readable, workspace: Workspace, rasterPages: Int): AnalysisEnd {
        val end = when {
            file.hasChanged -> AnalysisEnd.OriginalChanged
            !request.analysis -> notAsked
            !EngineRuntime.analysedPlace.take(this, rules.placeWaitMillis) { leaving } -> placeTaken
            // Lu après l'attente de la place : un autre travail a pu épuiser le processus entre-temps.
            EngineRuntime.isExhausted -> AnalysisEnd.Cancelled
            else -> analysed(file, workspace, rasterPages)
        }
        val judged = end == AnalysisEnd.Analysed || end is AnalysisEnd.RenderOnly
        return if (judged && file.hasChanged) AnalysisEnd.OriginalChanged else end
    }

    /** L'issue de l'analyse ; ce qui la fait finir avant son terme, traduit par [analysisEndOf] (R-22). */
    private fun analysed(file: SessionInput.Readable, workspace: Workspace, rasterPages: Int): AnalysisEnd =
        endingIn(::analysisEndOf) {
            try {
                slot.during(::checkpoint) { judged(file, workspace, rasterPages) }
            } catch (expected: TooLargeException) {
                AnalysisEnd.RenderOnly(RenderOnlyReason.TOO_LARGE)
            } catch (expected: InputReadException) {
                // L'entrée qui ne se lit plus : une cause hors du document, qui laisse le rendu (C.1, point 1).
                AnalysisEnd.RenderOnly(RenderOnlyReason.READ_FAILED)
            }
        }

    /**
     * La passe d'avant PdfBox, puis l'ouverture, sur un canal à PdfBox seul ([admittedRead]) : `DocumentOpener` le
     * prend, le ferme sur un refus et à la fermeture du document ; le descripteur de la session reste à la session
     * (point 5).
     */
    private fun judged(file: SessionInput.Readable, workspace: Workspace, rasterPages: Int): AnalysisEnd =
        admittedRead(file.descriptor, limits, workspace, slot::check) { channel, memory ->
            opened(rules.pdfBox.open(channel, request.password, memory, slot::check), file, workspace, rasterPages)
        }.orIfRefused { AnalysisEnd.RenderOnly(RenderOnlyReason.TOO_LARGE) }

    /**
     * Le verdict sur ce qu'a donné l'ouverture de [file] : un refus de PdfBox (mot de passe, illisible) laisse le document se
     * regarder (B1) ; ouvert, la session le tient, avec [workspace], et ses faits sont jugés sous `OpenedDocument.checked`.
     */
    private fun opened(
        opening: Opening,
        file: SessionInput.Readable,
        workspace: Workspace,
        rasterPages: Int,
    ): AnalysisEnd = when (opening) {
        is Opening.Refused -> AnalysisEnd.RenderOnly(RenderOnlyReason.UNREADABLE)
        is Opening.Opened -> opening.document.also { document = AnalysedDocument(it, file, workspace) }.let { opened ->
            opened.checked { verdictOn(opened.facts, rasterPages) }
        }
    }

    /** Ce que disent les faits du document ouvert : ses pages sous leur plafond (point 4), puis ses rangs (point 8). */
    private fun verdictOn(facts: DocumentFacts, rasterPages: Int): AnalysisEnd = when {
        limits.pages.refusal(facts.pages.toLong()) != null -> AnalysisEnd.RenderOnly(RenderOnlyReason.TOO_LARGE)
        !facts.pageTreeRegular || facts.pages != rasterPages -> AnalysisEnd.RenderOnly(RenderOnlyReason.RANKS)
        else -> AnalysisEnd.Analysed
    }

    /** Le point d'annulation de l'analyse : il lève dès que la session n'est plus ouverte (point 1). */
    private fun checkpoint() {
        if (!open()) throw JobCancelledException()
    }

    private companion object {
        val notAsked = AnalysisEnd.RenderOnly(RenderOnlyReason.NOT_ASKED)
        val placeTaken = AnalysisEnd.RenderOnly(RenderOnlyReason.PLACE_TAKEN)
        val unavailable = SessionStep.Ended(SessionTaskEnd.Unavailable)

        /** Le point de la fermeture du document : rien à annuler. */
        val NOTHING_TO_CANCEL: () -> Unit = {}
    }
}

/**
 * L'ouverture de PdfBox d'une analyse de session, que les règles choisissent ([SessionRules.pdfBox]) : l'ouverture
 * unique ([DocumentOpener.open]) en production, une sonde qui bloque l'analyse dans les tests (D-062, B.4, point 6).
 * Comme elle, elle prend [channel], et le ferme sur un refus.
 */
internal fun interface PdfBoxOpener {
    fun open(channel: FileChannel, password: Password?, memory: PdfMemory, checkpoint: () -> Unit): Opening
}

/** Ce que l'analyse d'une session dit au client, ou fait à sa place (D-062, B.4). */
internal sealed interface AnalysisEnd {
    /** Analysée : ses pages se relient à ses rangs (`analysed`). */
    data object Analysed : AnalysisEnd

    /** Rendue seulement, pour [reason] (`renderOnly`). */
    data class RenderOnly(val reason: RenderOnlyReason) : AnalysisEnd

    /** Annulée par la fermeture de la session, ou pas commencée dans un processus épuisé, qui s'arrête : rien à dire. */
    data object Cancelled : AnalysisEnd

    /** Le tas épuisé : le processus s'arrête (§3, point 10). */
    data object Exhausted : AnalysisEnd

    /** L'original changé depuis l'ouverture : la session est perdue (C.1, point 4). */
    data object OriginalChanged : AnalysisEnd
}

/**
 * L'issue d'une analyse que [end] a fait finir avant son terme (D-062, B.4, point 10) : un fichier qui fait déborder
 * la pile donne `UNREADABLE` ; le disque plein, une cause hors du document, `NO_SPACE`, et la session reste pour le
 * rendu (« Précisions de C », C.1, point 1) ; toute autre erreur est une erreur du moteur, `INTERNAL`, jamais
 * confondue avec un refus du document.
 */
internal fun analysisEndOf(end: JobEnd): AnalysisEnd = when (end) {
    JobEnd.Cancelled -> AnalysisEnd.Cancelled
    is JobEnd.Refused -> AnalysisEnd.RenderOnly(RenderOnlyReason.UNREADABLE)
    is JobEnd.Failed -> when (end.failure) {
        Failure.OutOfMemory -> AnalysisEnd.Exhausted
        Failure.StorageFull -> AnalysisEnd.RenderOnly(RenderOnlyReason.NO_SPACE)
        else -> AnalysisEnd.RenderOnly(RenderOnlyReason.INTERNAL)
    }
    // Une analyse ne planifie ni n'exécute d'outil : jamais rendu par `endingIn`, comme toute autre erreur du moteur.
    is JobEnd.Planned, is JobEnd.Done -> AnalysisEnd.RenderOnly(RenderOnlyReason.INTERNAL)
}
