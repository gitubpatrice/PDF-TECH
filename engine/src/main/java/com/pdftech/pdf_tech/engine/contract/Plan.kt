package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Ce qu'un outil fera perdre ou exposer, que l'utilisateur doit accepter avant `run` (R-12, D-052) : un code, que
 * l'interface traduit (R-23).
 */
public sealed interface Consequence : Parcelable {
    /** La structure du document est à réparer : la réécriture complète fait perdre sa signature (D-049). */
    @Parcelize
    public data object SignatureLost : Consequence

    /** Les droits d'usage d'Adobe (`/UR3`) sont retirés : une réécriture complète les invaliderait (D-049). */
    @Parcelize
    public data object UsageRightsRemoved : Consequence

    /**
     * Chiffré, sans les deux mots de passe : la modification s'ajoute à la fin du fichier, et la version d'avant y
     * reste, lisible par qui a le mot de passe (D-049).
     */
    @Parcelize
    public data object HistoryKept : Consequence
}

/** Ce que l'écran montre avant le travail, sans demander d'accord (R-12). */
public sealed interface Notice : Parcelable {
    /**
     * Ajout à un document signé : chaque signature reste valide pour la version qu'elle a signée, et les lecteurs
     * indiqueront que le document a été modifié après (D-049).
     */
    @Parcelize
    public data object SignedRevisionKept : Notice
}

/** Ce qu'un plan fait accepter et ce qu'il montre, comparés par valeur : `run` refuse s'ils ont changé (R-12). */
@Parcelize
public data class PlanTerms(
    val consequences: Set<Consequence> = emptySet(),
    val notices: Set<Notice> = emptySet(),
) : Parcelable

/**
 * Ce que `check` a trouvé : rien n'y refuse [request], et voici ses [terms]. Seul le client le fabrique, à la réception
 * des termes : sauter `check` ne compile pas. Il ne traverse pas le Binder (docs/03-ARCHITECTURE.md §5).
 */
public class Plan<out V : ToolValue> internal constructor(
    public val request: ToolRequest<V>,
    public val terms: PlanTerms,
) {
    /**
     * Le plan, avec les conséquences que l'utilisateur a acceptées. Le moteur vérifie l'accord à `run` (D-052) : une
     * conséquence non acceptée y fait refuser la tâche ([Refusal.NeedsConsent]), sans rien écrire.
     */
    public fun accept(consented: Set<Consequence>): AcceptedPlan<V> = AcceptedPlan(request, terms, consented)
}

/** Un plan, les termes que l'utilisateur a vus et ce qu'il en a accepté : ce que `run` exécute, s'ils tiennent encore. */
public class AcceptedPlan<out V : ToolValue> internal constructor(
    public val request: ToolRequest<V>,
    public val seen: PlanTerms,
    public val consented: Set<Consequence>,
)
