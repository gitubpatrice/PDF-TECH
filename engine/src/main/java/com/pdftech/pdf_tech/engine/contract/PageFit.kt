package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** La taille d'une page en points (1/72 de pouce), sa rotation appliquée : ce qu'en dit PdfRenderer. */
@Parcelize
public data class PageSize(val width: Float, val height: Float) : Parcelable {
    /** Dessinable : une taille sans aire, ou qui n'est pas un nombre (un `MediaBox` hostile), se pose en carré blanc. */
    val usable: Boolean get() = width.isFinite() && height.isFinite() && width > 0f && height > 0f
}

/** Un rectangle de pixels, bords droit et bas exclus. */
@Parcelize
public data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) : Parcelable {
    val width: Int get() = right - left

    val height: Int get() = bottom - top

    val isEmpty: Boolean get() = width <= 0 || height <= 0

    /** Les pixels communs à ce rectangle et à [other] ; vide s'il n'y en a pas. */
    public fun intersect(other: PixelRect): PixelRect =
        PixelRect(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))
}

/**
 * Ce que l'écran demande d'une page : la boîte de la page dans une colonne de [width] pixels, ou sa partie [region]
 * (une tuile, sous un zoom), en [maxPixels] pixels au plus.
 */
@Parcelize
public data class PageFrame(val width: Int, val region: PixelRect? = null, val maxPixels: Long) : Parcelable {
    init {
        require(width > 0) { "colonne sans largeur" }
        require(maxPixels > 0) { "image sans pixel" }
    }
}

/**
 * Le rendu d'une partie d'une page : une image de [width] × [height] pixels, où un point (x, y) de la page va en
 * (x × [scale] + [dx], y × [scale] + [dy]). Une [scale] nulle ne dessine rien : la page n'a pas de taille dessinable.
 */
public data class PageRender(val width: Int, val height: Int, val scale: Float, val dx: Float, val dy: Float)

/**
 * Comment la visionneuse pose une page et la rend : UNE règle pour l'écran, qui pose les pages avant de toutes les
 * connaître, et pour `:pdf`, qui les rend. Reprise de `PdfPageFit` de Read Files Tech (3f474a8, D-062 B7).
 *
 * Une page remplit la largeur de la colonne, dans une boîte dont la hauteur suit le rapport de la page, borné à
 * [MAX_ASPECT] : une page de 1 × 100 000 points se dessine dans une boîte seize fois plus haute que large, jamais en une
 * colonne cent mille fois plus haute, ni en milliers de fils sur un écran (le `MediaBox` géant du corpus). Pure : les
 * mêmes nombres des deux côtés, éprouvés sur la JVM.
 */
public object PageFit {
    /** Le plus haut (ou le plus large) que devient la boîte d'une page, rapportée à sa largeur (ou sa hauteur). */
    public const val MAX_ASPECT: Float = 16f

    /**
     * Les pixels d'une image de page, au plus, quoi que demande l'écran. **Provisoire** : le budget natif du rendu le
     * fixera, deux images au plafond devant tenir avec les tampons de PDFium (D-062, C1 ; mesuré en E).
     */
    public const val MAX_PIXELS: Long = 16_000_000L

    /** La hauteur de la boîte de [page] dans une colonne de [width] pixels. */
    public fun boxHeight(page: PageSize, width: Int): Int {
        val ratio = if (page.usable) (page.height / page.width).coerceIn(1 / MAX_ASPECT, MAX_ASPECT) else 1f
        return max(1, (width * ratio).roundToInt())
    }

    /**
     * Le rendu que demande [frame] de la boîte de [page], toute la boîte sans région, en [PageFrame.maxPixels] pixels
     * au plus, jamais plus de [MAX_PIXELS] : au-delà, l'image est plus petite que la région, et se dessine étirée sur
     * elle. Une page n'est donc jamais trop grande pour se rendre (D-062, C.2). Nul si la région manque la boîte.
     */
    public fun render(page: PageSize, frame: PageFrame): PageRender? {
        val box = PixelRect(0, 0, frame.width, boxHeight(page, frame.width))
        val wanted = (frame.region ?: box).intersect(box)
        if (wanted.isEmpty) return null
        val area = wanted.width.toLong() * wanted.height
        val budget = min(frame.maxPixels, MAX_PIXELS)
        val shrink = min(1.0, sqrt(budget.toDouble() / area))
        // Un côté réduit à moins d'un pixel en garde un : l'autre fait alors tous les pixels, et se borne au plafond.
        val outWidth = (wanted.width * shrink).toLong().coerceIn(1, budget).toInt()
        val outHeight = (wanted.height * shrink).toLong().coerceIn(1, budget).toInt()
        return if (page.usable) placed(page, box, wanted, outWidth, outHeight) else PageRender(outWidth, outHeight, 0f, 0f, 0f)
    }

    /** [page] ajustée et centrée dans sa [box] (une page au rapport borné y laisse une marge), vue par [region]. */
    private fun placed(page: PageSize, box: PixelRect, region: PixelRect, width: Int, height: Int): PageRender {
        val fit = min(box.width / page.width, box.height / page.height)
        val left = (box.width - page.width * fit) / 2
        val top = (box.height - page.height * fit) / 2
        val x = width.toFloat() / region.width
        val y = height.toFloat() / region.height
        // Une échelle pour les deux axes : la réduction est la même sur les deux, aux arrondis des côtés de l'image près.
        return PageRender(width, height, fit * min(x, y), (left - region.left) * x, (top - region.top) * y)
    }
}
