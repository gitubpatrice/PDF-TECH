package com.pdftech.pdf_tech.engine.contract

/** Où en sont les annotations d'une page, que rend [Session.overlay]. */
public sealed interface PageOverlay {
    /** Prêtes : le prochain rendu de la page les montre. */
    public data object Ready : PageOverlay

    /** La page n'en a aucune à ajouter à ce que dessine PdfRenderer. */
    public data object Nothing : PageOverlay

    /**
     * Elles ne se montreront pas : trop nombreuses, trop lourdes, ou refusées par PdfRenderer. La page se rend sans elles, et
     * l'écran le dit.
     */
    public data object NotDrawable : PageOverlay

    /** Le moteur n'a pas pu : [Failure.StorageFull], à redemander une fois la place faite, ou une erreur du moteur. */
    public data class Failed(val failure: Failure) : PageOverlay

    /**
     * La session ne les prépare pas : elle ne fait que rendre, ou elle a fini. [Session.state] dit pourquoi, parfois un
     * instant après, comme pour [PageText.Unavailable].
     */
    public data object Unavailable : PageOverlay
}

/** Ce que l'image d'une page montre de ses annotations ([Rendering.Rendered]). */
public enum class Annotations {
    /** Elles y sont. */
    SHOWN,

    /** La page n'en a aucune à ajouter ; [Session.overlay] l'a dit. */
    NONE,

    /** Elles n'y sont pas : pas encore préparées, oubliées depuis, ou [PageOverlay.NotDrawable]. [Session.overlay] le dit. */
    NOT_SHOWN,
}
