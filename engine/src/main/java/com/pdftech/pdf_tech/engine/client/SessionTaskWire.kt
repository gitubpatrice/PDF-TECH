package com.pdftech.pdf_tech.engine.client

import android.os.Parcelable
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.PageWord
import com.pdftech.pdf_tech.engine.contract.TextMatch
import kotlinx.parcelize.Parcelize

// Ce qui traverse la frontière pour une tâche de session (D-062, D.2.3), comme `SessionWire.kt` pour la session. Les
// enveloppes sont des classes concrètes, dont la souche AIDL lit le `CREATOR` (voir [JobRequest]).

/** Ce qu'une tâche de session lit du document analysé. */
internal sealed interface SessionDemand : Parcelable {
    /** Les mots de la page de rang [page]. */
    @Parcelize
    data class Text(val page: Int) : SessionDemand

    /** Les occurrences de [query], de la page [from] à la dernière, puis de la première à celle d'avant [from] (D.3). */
    @Parcelize
    data class Search(val query: String, val from: Int) : SessionDemand

    /** Le calque des annotations de la page de rang [page] (D.4.3). */
    @Parcelize
    data class Overlay(val page: Int) : SessionDemand
}

/** L'enveloppe d'une demande ; [id], unique dans sa session, vient du client, qui l'annule et l'accuse par lui. */
@Parcelize
internal class SessionTaskRequest(val id: Long, val demand: SessionDemand) : Parcelable

/** Un morceau du résultat d'une tâche. */
internal sealed interface SessionPart : Parcelable {
    /** Des mots de la page, qui suivent ceux du morceau d'avant. */
    @Parcelize
    class Words(val words: List<PageWord>) : SessionPart

    /** Des occurrences de la page [page], qui suivent celles du morceau d'avant ; [endsPage] : le dernier de la page. */
    @Parcelize
    class Matches(
        val page: Int,
        val matches: List<TextMatch>,
        val isComplete: Boolean,
        val endsPage: Boolean,
    ) : SessionPart
}

/** L'enveloppe d'un morceau : [MAX_BYTES] octets sur le fil au plus. */
@Parcelize
internal class TaskPart(val part: SessionPart) : Parcelable {
    companion object {
        /**
         * Le tampon des appels `oneway` que reçoit l'appli fait un demi-Mio, pour tout son processus. Quatre morceaux en vol
         * pour chacune des trois sortes de tâche (texte, recherche, calque) en prennent 384 Kio.
         */
        const val MAX_BYTES = 32 * 1024
    }
}

/** La fin d'une tâche de session, telle que le service la dit. */
internal sealed interface SessionTaskEnd : Parcelable {
    /** La page est lue, ses mots tous envoyés ; [isComplete] : elle les portait tous. */
    @Parcelize
    data class TextRead(val isComplete: Boolean) : SessionTaskEnd

    /** La recherche a fini ; [isTruncated] : à sa borne d'occurrences, sans tout lire. */
    @Parcelize
    data class Searched(val isTruncated: Boolean) : SessionTaskEnd

    /** Ce que la session sait maintenant du calque de la page. */
    @Parcelize
    data class Overlaid(val overlay: KnownOverlay) : SessionTaskEnd

    @Parcelize
    data class Failed(val failure: Failure) : SessionTaskEnd

    /** Rien à lire : pas de document analysé, une session fermée ou perdue, un processus qui va s'arrêter. */
    @Parcelize
    data object Unavailable : SessionTaskEnd

    /** Arrêtée sur demande du client, qui n'y lit que l'obéissance de `:pdf` (chien de garde). */
    @Parcelize
    data object Cancelled : SessionTaskEnd
}

/** Ce qu'une session retient du calque d'une page : prêt, rien à dessiner, ou rien qui se dessine. */
internal enum class KnownOverlay { READY, NOTHING, NOT_DRAWABLE }

/** L'enveloppe de la fin d'une tâche de session. */
@Parcelize
internal class TaskEnd(val end: SessionTaskEnd) : Parcelable
