package com.pdftech.pdf_tech.engine.document

/**
 * La somme de deux tailles, positives ou nulles, arrêtée au plus grand `Long` plutôt que de déborder. Une taille
 * négative est un défaut : saturée, elle ferait refuser faute de place un document qui tient.
 */
internal infix fun Long.plusSaturated(other: Long): Long {
    require(this >= 0 && other >= 0) { "une taille négative : $this + $other" }
    return if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other
}

/** Le produit de deux tailles, positives ou nulles, arrêté au plus grand `Long` : comme [plusSaturated]. */
internal infix fun Long.timesSaturated(other: Long): Long {
    require(this >= 0 && other >= 0) { "une taille négative : $this × $other" }
    return if (other != 0L && this > Long.MAX_VALUE / other) Long.MAX_VALUE else this * other
}
