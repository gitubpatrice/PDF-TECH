package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** Une occurrence d'une recherche : un quadrilatère par ligne qu'elle touche, en espace utilisateur. */
@Parcelize
public data class TextMatch(val quads: List<Quad>) : Parcelable

/** Ce que dit une recherche ([Session.search]) : une page lue après l'autre, puis sa fin, une fois. */
public sealed interface SearchEvent {
    /**
     * La page [page] est lue ; [matches], ses occurrences, dans l'ordre du contenu, parfois aucune. [isComplete] est faux si
     * tout son texte n'a pas pu se lire ([PageText.Read]) : ne rien y trouver ne prouve alors rien.
     */
    public class PageSearched(
        public val page: Int,
        public val matches: List<TextMatch>,
        public val isComplete: Boolean,
    ) : SearchEvent

    /** Finie. [isTruncated] : arrêtée à sa borne d'occurrences, dans la dernière page dite, il en restait. */
    public data class Finished(val isTruncated: Boolean) : SearchEvent

    /** Le moteur n'a pas pu continuer ([PageText.Failed]). */
    public data class Failed(val failure: Failure) : SearchEvent

    /** La session ne lit pas le texte, ou a fini ([PageText.Unavailable]). */
    public data object Unavailable : SearchEvent
}
