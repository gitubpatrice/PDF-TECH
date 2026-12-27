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

    /** Ce qui a empêché le travail en cours de route, sans que rien l'ait jugé d'avance ; rien n'est publié. */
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

    /**
     * Chiffré par un procédé que le moteur ne connaît pas, ou ne sait pas réécrire tel quel : des chaînes ou des flux
     * laissés en clair, des pièces jointes chiffrées à part (le chiffrement « pièces jointes seules »). Aucun mot de
     * passe n'y change rien.
     */
    @Parcelize
    public data object UnknownEncryption : Refusal

    /**
     * Ouvert avec le mot de passe utilisateur, le document refuse [right], le plus direct de ceux qu'il faudrait. Le
     * mot de passe du propriétaire le lève.
     */
    @Parcelize
    public data class RightDenied(val right: DocumentRight) : Refusal

    /** Le document est certifié par son auteur, et ne permet plus que [allowed]. Rien ne le lève. */
    @Parcelize
    public data class Certified(val allowed: AllowedChanges) : Refusal

    /**
     * Une signature d'approbation a verrouillé le document (PDF 2.0), qui ne permet plus que [allowed]. Rien ne le
     * lève.
     */
    @Parcelize
    public data class SignatureLocked(val allowed: AllowedChanges) : Refusal

    /** Le champ [field], que la demande écrit, est verrouillé par une signature (FieldMDP). Rien ne le lève. */
    @Parcelize
    public data class LockedField(val field: String) : Refusal

    /**
     * La structure du document est à réparer, ce qui demande de le réécrire en entier ; chiffré, il ne se réécrit
     * qu'avec ses deux mots de passe. Ouvert par l'utilisateur, il manque celui du propriétaire ; ouvert par le
     * propriétaire, celui de l'utilisateur ne se retrouve pas toujours (un AES-256, ou un mot de passe de plus de
     * 30 octets dans un chiffrement plus ancien) : il faut alors les deux.
     */
    @Parcelize
    public data object RepairNeedsBothPasswords : Refusal

    /**
     * La structure du document est à réparer, ce qui demande de le réécrire en entier, donc de le rechiffrer. Ses deux
     * mots de passe sont connus, mais le chiffrement neuf ne les garderait pas tels quels : un mot de passe
     * propriétaire vide, un caractère que sa norme refuse ou change. Aucun mot de passe n'y peut rien.
     */
    @Parcelize
    public data object RepairCannotKeepPasswords : Refusal

    /** La demande porte les deux mots de passe, mais le premier ouvre le document en utilisateur, pas en propriétaire. */
    @Parcelize
    public data object NotTheOwnerPassword : Refusal

    /** Le second mot de passe de la demande n'est pas celui de l'utilisateur ; le premier est bien celui du propriétaire. */
    @Parcelize
    public data object WrongUserPassword : Refusal

    /**
     * Le document a changé depuis le plan accepté, et ses termes avec lui ; aucune sortie. L'écran repasse par `check`,
     * qui rend les termes nouveaux (R-12).
     */
    @Parcelize
    public data object PlanChanged : Refusal

    /** Les conséquences [missing] du plan n'ont pas été acceptées ; aucune sortie (R-12). */
    @Parcelize
    public data class NeedsConsent(val missing: Set<Consequence>) : Refusal {
        init {
            require(missing.isNotEmpty()) { "un accord manquant sans conséquence" }
        }
    }

    /**
     * La place manque sur le téléphone (R-20, D-057) : pour la copie du document, avant de le lire (ce refus vient
     * alors seul, rien n'ayant été jugé), ou pour la sortie, une fois le document jugé. Il faudrait libérer
     * [missingBytes] octets de plus, Android gardant en outre sa réserve de stockage bas. Aucune sortie.
     */
    @Parcelize
    public data class NotEnoughSpace(val missingBytes: Long) : Refusal {
        init {
            require(missingBytes > 0) { "une place manquante nulle" }
        }
    }

    /**
     * Le document dépasse le plafond [kind] de l'outil, qui vaut [ceiling] (R-13, D-060). La taille du fichier et celle
     * de la révision viennent sans `NotEnoughSpace` : libérer de la place n'y changerait rien. Aucune sortie.
     */
    @Parcelize
    public data class TooLarge(val kind: LimitKind, val ceiling: Long) : Refusal {
        init {
            require(ceiling > 0) { "un plafond nul" }
        }
    }

    /**
     * Deux sessions sont déjà ouvertes (D-062, B3) : l'appli en ferme une avant d'en ouvrir une autre. Une ouverture qui
     * suit une fermeture attend que `:pdf` ait rendu la session fermée, plutôt que d'être refusée.
     */
    @Parcelize
    public data object TooManySessions : Refusal
}

/** Ce qui a empêché une tâche de finir : un code, jamais un texte (R-23). */
public sealed interface Failure : Parcelable {
    /**
     * Le processus `:pdf` s'est arrêté pendant la tâche : planté sur un fichier, arrêté faute de mémoire ou par le
     * chien de garde (§3).
     */
    @Parcelize
    public data object EngineStopped : Failure

    /**
     * Le document demande plus de mémoire que ce téléphone n'en accorde à `:pdf` : une tâche à la fois, et rien d'un
     * document ne reste à la suivante (D-060, F1 à F4). La même demande y échouera de même, et libérer de la mémoire n'y
     * change rien. Ce n'est pas un refus : rien ne l'a jugé d'avance. Le client arrête alors `:pdf`, dont le tas épuisé
     * n'est plus sûr (§3).
     */
    @Parcelize
    public data object OutOfMemory : Failure

    /** Une erreur de programmation. Aucune entrée ne doit y mener : la matrice de contrat le vérifie (R-11). */
    @Parcelize
    public data object Internal : Failure

    /** L'appli n'a pas pu ouvrir [input] quand le moteur l'a demandée. */
    @Parcelize
    public data class InputUnavailable(val input: InputRef, val problem: InputProblem) : Failure

    /**
     * Le stockage du téléphone s'est rempli pendant la tâche (D-057, §7) : rien n'est publié. De la place libérée,
     * la même demande peut se relancer. Jamais un refus du document : un disque plein n'en dit rien.
     */
    @Parcelize
    public data object StorageFull : Failure
}

/** Ce que suit l'écran d'une tâche : sa progression, puis son issue, toujours le dernier événement. */
public sealed interface JobEvent<out V> {
    /** [done] unités sur [total] (R-09) ; regroupée en route, seule la dernière compte. */
    public data class Progress(val done: Int, val total: Int) : JobEvent<Nothing>

    public data class Finished<out V>(val outcome: Outcome<V>) : JobEvent<V>
}
