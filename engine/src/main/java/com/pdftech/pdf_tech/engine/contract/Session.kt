package com.pdftech.pdf_tech.engine.contract

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Un document ouvert pour être regardé (D-062, B) : la visionneuse, ou l'écran d'un outil qui montre des vignettes ou
 * demande le nombre de pages. Il vit dans `:pdf` jusqu'à [close], ou jusqu'à ce qu'une perte le finisse
 * ([SessionState.Ended]).
 */
public interface Session : AutoCloseable {
    /** Le nombre de pages, celui de PdfRenderer : ce que l'utilisateur voit (B5.5). */
    public val pages: Int

    /** La taille de la première page ; les autres se découvrent à leur rendu, comme dans Read Files Tech (B1). */
    public val firstPage: PageSize

    /**
     * Ce téléphone peut montrer l'état d'avant de certaines pages (D-062, B.5) : son PdfRenderer (Android 11 à 15)
     * cache une révision de ce document, ou ne se laisse pas juger, et la session n'a pas pu le réécrire. L'écran en
     * fait un avertissement.
     */
    public val hidesRevisions: Boolean

    /** Où en est la session ; [SessionState.Ended], la dernière valeur, ne change plus. */
    public val state: StateFlow<SessionState>

    /**
     * L'image de la page [page] (de 0 à [pages] − 1), cadrée par [frame] ([PageFit]) : l'appelant la possède, et la
     * recycle. Un rendu à la fois : un second attend le premier. Une coroutine annulée pendant un rendu en attend la
     * fin (un appel au moteur ne s'interrompt pas) ; l'image est alors recyclée.
     *
     * @throws IllegalArgumentException [page] n'est pas une page du document.
     */
    public suspend fun render(page: Int, frame: PageFrame): Rendering

    /**
     * Le texte de la page [page] (de 0 à [pages] − 1). Demandé pendant l'analyse, il en attend la fin ; une session qui ne
     * fait que rendre n'en a pas ([PageText.Unavailable]). Un texte à la fois : un second attend le premier. Une coroutine
     * annulée arrête la lecture.
     *
     * @throws IllegalArgumentException [page] n'est pas une page du document.
     */
    public suspend fun text(page: Int): PageText

    /**
     * Cherche [query] dans le document, de la page [from] à la dernière, puis de la première à celle d'avant : la première
     * occurrence dite est celle qui suit, en avançant. Sans casse, et ligatures défaites ; les accents comptent ; un saut de ligne vaut
     * une espace. Une demande vide, ou de seuls blancs, ne lit rien et finit.
     *
     * Rien ne commence avant la collecte ; la cesser arrête la recherche, et qui collecte lentement la ralentit. Demandée
     * pendant l'analyse, elle en attend la fin. Une recherche à la fois : une seconde attend la fin de la première.
     *
     * @throws IllegalArgumentException [from] n'est pas une page du document, ou [query] dépasse [MAX_QUERY] caractères.
     */
    public fun search(query: String, from: Int): Flow<SearchEvent>

    /**
     * Prépare les annotations de la page [page] (de 0 à [pages] − 1), que PdfRenderer ne dessine pas : prêtes
     * ([PageOverlay.Ready]), le prochain rendu de la page les montre ([Rendering.Rendered.annotations]). Une page rendue avant
     * se redemande. Demandées pendant l'analyse, elles en attendent la fin ; une session qui ne fait que rendre n'en a pas
     * ([PageOverlay.Unavailable]). Une page à la fois : une seconde attend la première. Une coroutine annulée arrête le
     * travail.
     *
     * @throws IllegalArgumentException [page] n'est pas une page du document.
     */
    public suspend fun overlay(page: Int): PageOverlay

    /**
     * Ferme la session sans attendre : plus rien ne s'y rend. Idempotent. Son espace de travail reste au moteur
     * jusqu'à [SessionState.Ended] (B4).
     */
    override fun close()

    public companion object {
        /** Les caractères d'une recherche, au plus. */
        public const val MAX_QUERY: Int = 256
    }
}

/**
 * Où en est une [Session] : `Analysing`, puis [Analysed] ou [RenderOnly], une fois ; puis [Closing] et [Ended]. L'issue
 * de l'analyse ne recouvre jamais la fermeture ni la fin.
 */
public sealed interface SessionState {
    /** Ouverte : les pages se rendent ; l'analyse du document n'est pas finie (B1). */
    public data object Analysing : SessionState

    /**
     * Ouverte et analysée : les pages se rendent, et le moteur tient le document lu, ses pages reliées à celles que l'on
     * voit (B1, B5.5).
     */
    public data object Analysed : SessionState

    /** Ouverte pour le rendu seul : les pages se rendent, et c'est tout, pour [reason] (B1, D-062 B.4). */
    public data class RenderOnly(val reason: RenderOnlyReason) : SessionState

    /**
     * Fermée, par l'appli ou par une perte qui laisse `:pdf` en vie ([SessionLoss.OriginalChanged]) ; il n'a pas fini de
     * rendre ce qu'elle tenait (B8).
     */
    public data object Closing : SessionState

    /**
     * Finie, par sa fermeture ([loss] nulle) ou par une perte. Plus rien n'en tourne dans `:pdf`, et son espace de
     * travail est à l'appli, qui l'efface (B4).
     */
    public data class Ended(val loss: SessionLoss?) : SessionState
}

/** Pourquoi une session n'est ouverte que pour le rendu (D-062, B.4). Aucune ne la ferme : ses pages se rendent. */
public enum class RenderOnlyReason {
    /** L'analyse n'a pas été demandée : un écran de vignettes, un compte de pages. */
    NOT_ASKED,

    /** Une autre session ouverte tient la seule place analysée du moteur (C1). */
    PLACE_TAKEN,

    /** Le document dépasse les plafonds de la visionneuse (C1). */
    TOO_LARGE,

    /** Le moteur ne le lit pas (mot de passe, fichier abîmé), alors que PdfRenderer le montre (B1). */
    UNREADABLE,

    /** L'arbre de ses pages est irrégulier : les pages montrées ne se relient pas à celles du moteur (B5.5). */
    RANKS,

    /** Une erreur du moteur, jamais un refus du document. */
    INTERNAL,

    /**
     * L'entrée ne s'est plus lue pendant l'analyse : une cause hors du document, qui ne perd pas la session. La
     * visionneuse le dit sans rouvrir d'elle-même : la même erreur reviendrait (D-062, « Précisions de C », C.1).
     */
    READ_FAILED,

    /** Le disque a manqué de place pendant l'analyse : de même ; rouvrir, une fois la place libérée, la refait (C.1). */
    NO_SPACE,
}

/**
 * Ce qui a fini une session sans que l'appli l'ait fermée (B1). La visionneuse rouvre le document dans une session
 * neuve, et son budget de réouvertures ne compte que les pertes dont il est la cause (A4).
 */
public sealed interface SessionLoss {
    /**
     * `:pdf` s'est arrêté sans que ce document en soit tenu pour la cause : par le chien de garde d'une tâche, faute
     * de mémoire, ou planté sur un autre document (§3). Rouvrir ne coûte rien au budget.
     */
    public data object EngineStopped : SessionLoss

    /**
     * `:pdf` s'est arrêté pendant que PdfRenderer rendait la page [page] de ce document (A3) : rouvrir entame le
     * budget, et cette page ne se redemande pas. Un arrêt par le système à ce moment (le manque de mémoire de
     * l'appareil) ne se distingue pas d'un plantage sur la page.
     */
    public data class PageStopped(val page: Int) : SessionLoss

    /**
     * `:pdf` s'est arrêté pendant que PdfRenderer dessinait les annotations de la page [page], ou les a refusées sous
     * Android 8, ce qui le perd aussi (D-062, D.4) : rouvrir entame le budget, et la page se montre sans les redemander.
     */
    public data class OverlayStopped(val page: Int) : SessionLoss

    /**
     * Le tas de `:pdf` s'est épuisé pendant l'analyse de ce document (C.1, point 3), une lecture de son texte (D.2.3) ou la
     * préparation de ses annotations (D.4.3) : rouvrir entame le budget. Rouvert sans analyse, il se rend encore ; la
     * visionneuse en décide.
     */
    public data object OutOfMemory : SessionLoss

    /**
     * Le fichier a été modifié pendant que la session le lisait (C.1, point 4) : ce qu'elle a montré ou analysé n'est
     * plus lui. Rouvrir lit la nouvelle version, et ne coûte rien au budget. Une détection au mieux, par sa taille et sa
     * date ; un fichier remplacé par un autre, et non réécrit, ne la déclenche pas : la session montre l'ancien.
     */
    public data object OriginalChanged : SessionLoss
}

/** L'issue d'un rendu de page. */
public sealed interface Rendering {
    /**
     * L'image de la page, la taille de la page, que l'écran n'avait peut-être pas encore (B1), et ce qu'elle montre de ses
     * annotations.
     */
    public class Rendered(
        public val image: Bitmap,
        public val page: PageSize,
        public val annotations: Annotations,
    ) : Rendering

    /** PdfRenderer n'a pas su rendre cette page ; les autres se rendent toujours (B6). */
    public data object PageUnrenderable : Rendering

    /** La session a fini avant le rendu, ou pendant : [Session.state] dit comment. */
    public data object Ended : Rendering
}
