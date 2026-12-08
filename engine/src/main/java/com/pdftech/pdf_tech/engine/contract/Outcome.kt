package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * L'issue d'une tâche (D-052) : finie, refusée ou en échec. L'annulation n'en est pas une : côté appli, c'est
 * l'annulation de la coroutine qui collecte (§4).
 */
public sealed interface Outcome<out V> {
    public data class Done<out V>(val value: V) : Outcome<V>

    /** Ce que le document ou la demande ne permet pas, tout à la fois (D-031) ; rien n'est publié. */
    public data class Refused(val reasons: List<Refusal>) : Outcome<Nothing> {
        init {
            require(reasons.isNotEmpty()) { "un refus sans motif" }
        }
    }

    /** Ce qui a empêché le travail sans tenir au document ni à la demande ; rien n'est publié. */
    public data class Failed(val failure: Failure) : Outcome<Nothing>
}

/**
 * Un motif de refus : un code, jamais un texte (R-23), que l'interface traduit. Les motifs arrivent avec les outils et
 * la garde qui les rendent (R-11).
 */
public sealed interface Refusal : Parcelable {
    /** Le document ne se lit pas : abîmé, ou ce n'est pas un PDF. */
    @Parcelize
    public data object Unreadable : Refusal

    /** Le document est protégé par un mot de passe, et la demande n'en porte pas. */
    @Parcelize
    public data object PasswordRequired : Refusal

    /** Le mot de passe de la demande n'ouvre pas le document. */
    @Parcelize
    public data object WrongPassword : Refusal

    /** Chiffré pour les certificats de ses destinataires (`/Adobe.PubSec`) : aucun mot de passe ne l'ouvre (D-004). */
    @Parcelize
    public data object CertificateEncryption : Refusal

    /** Chiffré par un procédé que le moteur ne connaît pas. */
    @Parcelize
    public data object UnknownEncryption : Refusal
}

/** Ce qui a empêché une tâche de finir : un code, jamais un texte (R-23). */
public sealed interface Failure : Parcelable {
    /**
     * Le processus `:pdf` s'est arrêté pendant la tâche : planté sur un fichier, arrêté faute de mémoire ou par le
     * chien de garde (§3).
     */
    @Parcelize
    public data object EngineStopped : Failure

    /** Le moteur a manqué de mémoire ; le client arrête alors `:pdf`, dont le tas épuisé n'est plus sûr (§3). */
    @Parcelize
    public data object OutOfMemory : Failure

    /** Une erreur de programmation. Aucune entrée ne doit y mener : la matrice de contrat le vérifie (R-11). */
    @Parcelize
    public data object Internal : Failure

    /** L'appli n'a pas pu ouvrir [input] quand le moteur l'a demandée. */
    @Parcelize
    public data class InputUnavailable(val input: InputRef, val problem: InputProblem) : Failure
}

/** Ce que suit l'écran d'une tâche : sa progression, puis son issue, toujours le dernier événement. */
public sealed interface JobEvent<out V> {
    /** [done] unités sur [total] (R-09) ; regroupée en route, seule la dernière compte. */
    public data class Progress(val done: Int, val total: Int) : JobEvent<Nothing>

    public data class Finished<out V>(val outcome: Outcome<V>) : JobEvent<V>
}
