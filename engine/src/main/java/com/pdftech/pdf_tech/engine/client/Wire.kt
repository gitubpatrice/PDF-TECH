package com.pdftech.pdf_tech.engine.client

import android.os.Binder
import android.os.Parcelable
import android.os.Process
import com.pdftech.pdf_tech.engine.contract.Consequence
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.InputFingerprint
import com.pdftech.pdf_tech.engine.contract.Outcome
import com.pdftech.pdf_tech.engine.contract.Plan
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal
import com.pdftech.pdf_tech.engine.contract.ToolRequest
import com.pdftech.pdf_tech.engine.contract.ToolValue
import kotlinx.parcelize.Parcelize

// Ce qui traverse la frontière avec `:pdf` (docs/03-ARCHITECTURE.md §3). Les deux côtés sont du même APK : pas de
// compatibilité entre versions à tenir. Ce qui ne passe pas d'un processus à l'autre n'a pas de paramètre de type.

/**
 * L'enveloppe d'une demande : une classe concrète, dont la souche AIDL lit le `CREATOR`, qui porte la demande scellée
 * et son étape. [id] vient du client, qui le connaît avant que `start` rende la main.
 */
@Parcelize
internal class JobRequest(val id: Long, val request: ToolRequest<*>, val stage: JobStage) : Parcelable

/**
 * L'étape d'une tâche (R-12) : faire son plan, ou l'exécuter. Le plan et le plan accepté ne traversent pas le Binder
 * (docs/03-ARCHITECTURE.md §5) : seuls passent les termes que l'utilisateur a vus, l'empreinte de l'entrée jugée
 * (D-057) et ce qu'il en a accepté.
 */
internal sealed interface JobStage : Parcelable {
    @Parcelize
    data object Check : JobStage

    @Parcelize
    data class Run(val seen: PlanTerms, val fingerprint: InputFingerprint, val consented: Set<Consequence>) : JobStage
}

/**
 * L'enveloppe de la fin d'une tâche ou d'une ouverture de session (voir [JobRequest]). [spoilsRenderer] : cette fin a
 * perdu PdfRenderer pour `:pdf` (D-062, B6), que le client arrête dès qu'il la reçoit, comme un tas épuisé.
 */
@Parcelize
internal class JobResult(val end: JobEnd, val spoilsRenderer: Boolean = false) : Parcelable

/** La fin d'une tâche, telle que le service la dit ; le client en fait une [Outcome] typée ([toOutcome]). */
internal sealed interface JobEnd : Parcelable {
    /** Le plan d'une étape `Check` : rien ne refuse la demande, voici ses termes et l'empreinte de l'entrée jugée. */
    @Parcelize
    data class Planned(val terms: PlanTerms, val fingerprint: InputFingerprint) : JobEnd

    /** La valeur d'une étape `Run`. */
    @Parcelize
    data class Done(val value: ToolValue) : JobEnd

    @Parcelize
    data class Refused(val reasons: List<Refusal>) : JobEnd

    @Parcelize
    data class Failed(val failure: Failure) : JobEnd

    /** Arrêtée sur demande. Le client a déjà cessé d'écouter ; il y lit seulement que `:pdf` a obéi (chien de garde). */
    @Parcelize
    data object Cancelled : JobEnd
}

/**
 * L'issue d'une étape `Run` que voit l'appli. La valeur doit être du type que la demande annonce
 * ([ToolRequest.valueType]), et un plan n'y a pas sa place : sinon, c'est une erreur de programmation du moteur. Une fin
 * `Cancelled` n'arrive jamais à une collecte en cours (seul le client annule, après l'avoir quittée) : si elle
 * arrivait, ce serait aussi une erreur.
 */
internal fun <V : ToolValue> JobEnd.toOutcome(request: ToolRequest<V>): Outcome<V> = when (this) {
    is JobEnd.Done -> request.valueType.let { type ->
        if (type.isInstance(value)) Outcome.Done(type.cast(value)) else Outcome.Failed(Failure.Internal)
    }
    is JobEnd.Planned, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)
    is JobEnd.Refused -> Outcome.Refused(reasons)
    is JobEnd.Failed -> Outcome.Failed(failure)
}

/** L'issue d'une étape `Check` : le plan de [request], que seul le client fabrique. Une valeur n'y a pas sa place. */
internal fun <V : ToolValue> JobEnd.toPlan(request: ToolRequest<V>): Outcome<Plan<V>> = when (this) {
    is JobEnd.Planned -> Outcome.Done(Plan(request, terms, fingerprint))
    is JobEnd.Done, JobEnd.Cancelled -> Outcome.Failed(Failure.Internal)
    is JobEnd.Refused -> Outcome.Refused(reasons)
    is JobEnd.Failed -> Outcome.Failed(failure)
}

/**
 * Le tas de `:pdf` est épuisé : son état n'est plus sûr. Le client l'arrête dès qu'il reçoit cette fin, même d'une
 * tâche qu'il a annulée (§3) ; le service la lui dit donc plutôt que `Cancelled`.
 */
internal val JobEnd.exhaustsEngine: Boolean get() = this == JobEnd.Failed(Failure.OutOfMemory)

/**
 * L'appelant de la transaction en cours est un processus de cette appli. Chaque binder de la frontière le vérifie,
 * comme `PdfBinder` de Read Files Tech (3f474a8, `PdfService.kt:82`) : le service n'est pas exporté, mais la garde tient
 * quoi qu'en dise un manifeste futur, et les binders du processus principal ouvrent des fichiers de l'utilisateur.
 */
internal fun callerIsThisApp(): Boolean = Binder.getCallingUid() == Process.myUid()

/** Les délais de la frontière, communs aux deux côtés. */
internal object Frontier {
    /** Pour qu'un processus démarre sur un téléphone chargé (Read Files Tech) ; au-delà, `:pdf` est dit arrêté. */
    const val START_MILLIS = 15_000L

    /**
     * Le délai de grâce d'une tâche annulée (§3, R-10) : au-delà, `:pdf` est arrêté. Deux fois l'écart le plus long
     * entre deux points d'annulation sur le Galaxy S9, au corpus de mesure, fois quatre pour un appareil plus lent,
     * arrondi à la seconde au-dessus (D-061, E3.5) : 2 × 2,07 s × 4, l'écriture de la révision au plafond.
     */
    const val GRACE_MILLIS = 17_000L

    /** Les sessions ouvertes à la fois dans `:pdf` (D-062, B3) : la visionneuse, et les vignettes d'un écran d'outil. */
    const val MAX_SESSIONS = 2

    /**
     * L'échéance d'un rendu de page (D-062, B7) : passé ce délai, le client arrête `:pdf` ([SessionCalls]). Quatre fois
     * le plus long appel entier mesuré sur le Galaxy S9 au plafond de pixels, arrondi à la seconde au-dessus (D-062,
     * précisions de B.3.2, et D.4.2) : 4 × (1,29 + 2 × 0,52) s, la page la plus lente des deux corpus rendue pendant
     * qu'elle-même tient le verrou dans une autre session, chacune sous un calque à son plafond.
     *
     * Elle borne aussi l'arrêt de `:pdf` par lui-même, qui attend la fin d'un passage dans PdfRenderer, sous le verrou
     * de rendu (`EngineRuntime.stop`).
     */
    const val RENDER_MILLIS = 10_000L

    /**
     * La libération d'une session fermée (D-062, B.4, point 6) : elle suit la fin de son rendu en vol ([RENDER_MILLIS])
     * et le retour de son analyse, annulée ([GRACE_MILLIS]). Le client l'attend au plus ce délai, puis arrête `:pdf`
     * ([SessionCalls]) ; une ouverture attend au plus ce délai une place qu'une session qui se ferme tient (B3 ; B.4,
     * point 3).
     */
    const val RELEASE_MILLIS = GRACE_MILLIS + RENDER_MILLIS
}
