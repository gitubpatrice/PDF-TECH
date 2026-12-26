package com.pdftech.pdf_tech.engine.raster

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.engine.contract.PageFit
import com.pdftech.pdf_tech.engine.contract.PageFrame
import com.pdftech.pdf_tech.engine.contract.PageRender
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.document.closeQuietly
import java.io.IOException

/**
 * Ouvre un document pour en rendre les pages (D-062, B5.3) : PdfRenderer en production ([PdfRendererOpener]) ; les
 * tests le ralentissent. Appelé sous le verrou de rendu du processus, comme tout ce qui touche PdfRenderer : PDFium
 * n'est pas sûr entre fils.
 */
internal fun interface RasterOpener {
    /**
     * Ouvre [file], avec [password] s'il en prend un ([takesPassword]). Ouvert, le document en devient propriétaire, et
     * le ferme avec lui (perdu, à la fin du processus ; [isSpoiled]) ; refusé, ou s'il lève, [file] reste à l'appelant.
     */
    fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening

    /**
     * Il prend un mot de passe : PdfRenderer, à partir de l'API 35 (`LoadParams` ; D-062, B.5, point 7). Sinon,
     * [open] n'en reçoit jamais.
     */
    val takesPassword: Boolean get() = false

    /**
     * L'ouvreur est perdu pour le reste du processus (D-062, B6) : rien ne s'y ouvre plus ([RasterOpening.Lost]) ni ne
     * s'y rend, ses documents se ferment sans lui, et seul un processus neuf le rend. L'appelant le lit sous le verrou de
     * rendu.
     */
    val isSpoiled: Boolean get() = false

    /**
     * Un refus le perd pour le processus ([isSpoiled]) : PdfRenderer sous Android 8.0 et 8.1 (D-062, B6). Une session
     * ne lui donne alors aucun chiffré que PdfBox lit (B.5.3, point 1).
     */
    val refusalSpoils: Boolean get() = false

    /**
     * Il dessine lui-même les champs de formulaire : PdfRenderer, à partir de l'API 35, pour une appli qui la vise
     * (`PlatformDrawingTest` ; D-062, D.4, point 1). Le calque des annotations les lui laisse alors.
     */
    val drawsFields: Boolean get() = false
}

/**
 * Ouvre un `dup` de [source] ([RasterOpener.open]) : ouvert, le document le ferme avec lui ; sinon, il se ferme ici. [source]
 * reste à l'appelant.
 */
internal fun RasterOpener.openCopyOf(source: ParcelFileDescriptor, password: Password?): RasterOpening {
    val given = source.dup()
    var opening: RasterOpening? = null
    try {
        return open(given, password).also { opening = it }
    } finally {
        if (opening !is RasterOpening.Opened) given.closeQuietly()
    }
}

/** Ce que rend l'ouverture d'un document à rendre. */
internal sealed interface RasterOpening {
    /** Ouvert, et sa première page avec : [firstPage] est sa taille. */
    class Opened(val document: RasterDocument, val firstPage: PageSize) : RasterOpening

    /** Chiffré : PdfRenderer ne reçoit pas de mot de passe avant l'API 35, et ne connaît pas tous les procédés. */
    data object Encrypted : RasterOpening

    /** Pas un PDF que PdfRenderer sache lire, un PDF sans page, ou dont la première ne s'ouvre pas. */
    data object Unreadable : RasterOpening

    /** L'ouvreur est perdu pour le processus ([RasterOpener.isSpoiled]) : le fichier n'y est pour rien. */
    data object Lost : RasterOpening
}

/** Un document ouvert pour en rendre les pages ; ses appels se font sous le verrou de rendu ([RasterOpener]). */
internal interface RasterDocument : AutoCloseable {
    /** Le nombre de pages, au moins une. */
    val pages: Int

    /**
     * L'image de la page [page] (de 0), cadrée par [frame] ([PageFit]), sur fond blanc ; nulle si PdfRenderer ne charge
     * pas la page, ou si la région du cadre la manque. L'appelant possède l'image.
     */
    fun render(page: Int, frame: PageFrame): RasterImage?

    /**
     * Dessine la première page de ce document, un calque, par-dessus [image], une page rendue au cadre [frame] : au même
     * endroit, à la même échelle. Faux, sans rien dessiner, si elle ne se charge pas ou n'a pas la taille de cette page.
     */
    fun drawOver(image: RasterImage, frame: PageFrame): Boolean

    override fun close()
}

/** L'image d'une page, et la taille de la page. */
internal class RasterImage(val image: Bitmap, val page: PageSize)

/**
 * PdfRenderer, repris de `PdfSession` de Read Files Tech (3f474a8, `PdfService.kt:239-271`) par recopie relue (D-062,
 * B7). Il dessine sur une image TRANSPARENTE : le blanc d'une page ne s'y dessine pas, d'où le fond blanc d'abord.
 *
 * Sous Android 8.0 et 8.1 (API 26 et 27), un refus le perd pour le processus ([isSpoiled] ; D-062, B6), lu dans AOSP
 * (`PdfUtils.cpp` 8.0 et 8.1, `fpdfview.cpp` de leur PDFium) et vu sous l'API 26 : PDFium garde sa dernière erreur dans
 * une variable globale, qu'il n'écrit qu'en cas d'échec et ne remet jamais à zéro, et `PdfUtils` la relit après chaque
 * appel. Après un refus, aucun document ne s'ouvre plus (`nativeGetPageCount` lève l'erreur gardée), et un document
 * ouvert lève en se fermant, avant d'avoir baissé le compte d'initialisation de PDFium. Android 9 a retiré ces
 * relectures.
 *
 * À partir de l'API 35, il prend un mot de passe (`LoadParams`, lu dans l'`android.jar` de l'API 35 ; D-062, B.5,
 * point 7).
 */
internal object PdfRendererOpener : RasterOpener {
    @Volatile
    private var spoiled = false

    override val isSpoiled: Boolean get() = spoiled

    override val takesPassword: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    override val refusalSpoils: Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1

    override val drawsFields: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    override fun open(file: ParcelFileDescriptor, password: Password?): RasterOpening {
        require(password == null || takesPassword) { "un mot de passe que PdfRenderer ne prend pas" }
        if (spoiled) return RasterOpening.Lost
        return try {
            val document = PdfRendererDocument(rendererOf(file, password))
            document.firstPage()?.let { firstPage -> RasterOpening.Opened(document, firstPage) } ?: run {
                // Fermer le document ferme [file] : l'appelant ne le ferme qu'une fois de plus, sans effet.
                document.close()
                RasterOpening.Unreadable
            }
        } catch (expected: SecurityException) {
            // Le mot de PdfRenderer pour « chiffré » : un mot de passe, ou un procédé que PDFium ne connaît pas (PubSec).
            refused(RasterOpening.Encrypted)
        } catch (expected: IOException) {
            refused(RasterOpening.Unreadable)
        }
    }

    /** PdfRenderer sur [file], avec [password] s'il y en a un. */
    private fun rendererOf(file: ParcelFileDescriptor, password: Password?): PdfRenderer =
        if (password != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            PdfRenderer(file, LoadParams.Builder().setPassword(password.text).build())
        } else {
            PdfRenderer(file)
        }

    /** [refusal], le refus de PDFium, qui perd PdfRenderer pour le processus sous Android 8 ([refusalSpoils]). */
    private fun refused(refusal: RasterOpening): RasterOpening {
        if (refusalSpoils) spoiled = true
        return refusal
    }
}

private class PdfRendererDocument(private val renderer: PdfRenderer) : RasterDocument {
    override val pages: Int = renderer.pageCount

    /**
     * La taille de la première page, sa rotation appliquée ; nulle s'il n'en a pas, ou s'il ne la charge pas : un arbre
     * des pages qui la compte sans l'avoir (D-062, B6). L'échec d'une page n'écrit pas l'erreur que garde PDFium : rien
     * n'est perdu.
     */
    fun firstPage(): PageSize? = if (pages == 0) null else loaded(0)?.use(::sizeOf)

    override fun render(page: Int, frame: PageFrame): RasterImage? = loaded(page)?.use { opened ->
        val size = sizeOf(opened)
        PageFit.render(size, frame)?.let { plan -> RasterImage(drawn(opened, plan), size) }
    }

    override fun drawOver(image: RasterImage, frame: PageFrame): Boolean = loaded(0)?.use { opened ->
        val plan = PageFit.render(image.page, frame)?.takeIf { sizeOf(opened) == image.page }
        if (plan != null) draw(opened, plan, image.image)
        plan != null
    } ?: false

    /**
     * La page [index], ouverte, si PdfRenderer la charge ; nulle sinon (D-062, B.5.4.1). Jusqu'à l'API 34, une page
     * qu'il ne charge pas lève « cannot load page » ; à partir de l'API 35, elle s'ouvre de taille nulle, et son rendu
     * ne dessine rien. Une page chargée n'a jamais de taille nulle : PDFium donne le format Letter à une `/MediaBox`
     * vide ou plate (mesuré sous les API 26, 29, 34, 35 et 36).
     */
    private fun loaded(index: Int): PdfRenderer.Page? {
        val page = try {
            renderer.openPage(index)
        } catch (expected: IllegalStateException) {
            // « cannot load page », jusqu'à l'API 34.
            return null
        }
        // De taille nulle, à partir de l'API 35 : fermée aussitôt, PdfRenderer n'ouvrant qu'une page à la fois.
        return if (page.width > 0 && page.height > 0) page else null.also { page.close() }
    }

    /** Perdu, PdfRenderer lèverait en se fermant l'erreur qu'il garde : il reste ouvert jusqu'à l'arrêt du processus. */
    override fun close() {
        if (!PdfRendererOpener.isSpoiled) renderer.close()
    }

    /** [page] dessinée selon [plan], sur fond blanc. */
    private fun drawn(page: PdfRenderer.Page, plan: PageRender): Bitmap {
        val image = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        var drawn = false
        try {
            image.eraseColor(Color.WHITE)
            draw(page, plan, image)
            drawn = true
        } finally {
            // Ses pixels sont dans le tas natif : une image ratée est rendue tout de suite, pas au ramasse-miettes.
            if (!drawn) image.recycle()
        }
        return image
    }

    /** Dessine [page] sur [image] selon [plan], par-dessus ce qui y est. */
    private fun draw(page: PdfRenderer.Page, plan: PageRender, image: Bitmap) {
        if (plan.scale <= 0f) return
        val transform = Matrix().apply {
            setScale(plan.scale, plan.scale)
            postTranslate(plan.dx, plan.dy)
        }
        page.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }

    private fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width.toFloat(), page.height.toFloat())
}
