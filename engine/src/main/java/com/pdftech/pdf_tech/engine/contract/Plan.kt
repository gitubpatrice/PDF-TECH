package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ce qu'un outil fera perdre ou exposer, que l'utilisateur doit accepter avant `run` (R-12, D-052) : un code, que
 * l'interface traduit (R-23).
 */
public sealed interface Consequence : Parcelable {
    /** La structure du document est à réparer : la réécriture complète fait perdre sa signature (D-049). */
    @Parcelize
    public data object SignatureLost : Consequence

    /**
     * Les droits d'usage d'Adobe (`/UR3`, `/UR` : les fonctions que Reader ouvre pour ce document) sont perdus : une
     * réécriture les retire, un ajout qui sort de ce qu'ils permettent les invalide (D-056).
     */
    @Parcelize
    public data object UsageRightsLost : Consequence

    /**
     * Document non signé, chiffré sans ses deux mots de passe ou marqué « ajouts seulement » : la modification
     * s'ajoute à la fin du fichier, et ce qu'il contenait avant y reste, lisible (D-049, D-056). Un document signé ne
     * la porte pas : garder sa version signée est le but même de l'ajout ([Notice.SignedRevisionKept]).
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
 *
 * [fingerprint] est celle de l'entrée jugée, que `run` exige de la copie qu'il exécute (D-057).
 */
public class Plan<out V : ToolValue> internal constructor(
    public val request: ToolRequest<V>,
    public val terms: PlanTerms,
    internal val fingerprint: InputFingerprint,
) {
    /**
     * Le plan, avec les conséquences que l'utilisateur a acceptées, après les avoir vues : seul l'écran commun des
     * outils l'appelle (R-12, règle de bytecode). Le moteur vérifie l'accord à `run` (D-052) : une conséquence non
     * acceptée y fait refuser la tâche ([Refusal.NeedsConsent]), sans aucune sortie. L'accord peut dépasser les
     * termes : le remplacement de l'original, que le moteur ne met jamais dans ses termes, la porte le lit dans
     * l'accord. L'accord est copié : l'ensemble de l'écran peut changer ensuite, pas ce qui a été accepté.
     */
    public fun accept(consented: Set<Consequence>): AcceptedPlan<V> =
        AcceptedPlan(request, terms, fingerprint, consented.toSet())
}

/**
 * Un plan, les termes que l'utilisateur a vus et ce qu'il en a accepté : ce que `run` exécute, s'ils tiennent encore,
 * sur l'entrée de l'empreinte [fingerprint]. Il ne sert qu'une fois : l'exécuter de nouveau est une erreur de
 * programmation (R-12).
 */
public class AcceptedPlan<out V : ToolValue> internal constructor(
    public val request: ToolRequest<V>,
    public val seen: PlanTerms,
    internal val fingerprint: InputFingerprint,
    public val consented: Set<Consequence>,
) {
    private val used = AtomicBoolean(false)

    /** Le prend pour l'exécuter ; la seconde fois, c'est une erreur de programmation. */
    internal fun claim() {
        check(used.compareAndSet(false, true)) { "un plan accepté ne s'exécute qu'une fois" }
    }
}
