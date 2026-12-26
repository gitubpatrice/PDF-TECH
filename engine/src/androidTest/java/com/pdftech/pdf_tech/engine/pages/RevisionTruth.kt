package com.pdftech.pdf_tech.engine.pages

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import com.pdftech.pdf_tech.engine.document.PageTreeCases
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import kotlin.math.roundToInt

/**
 * Le juge de la détection des révisions cachées, par l'appareil (D-062, B.5.4.2) : ce que PdfRenderer dessine de chaque
 * page d'un fichier depuis l'original, et depuis une copie écrite par PdfBox. La copie n'a qu'une table classique et
 * aucun flux d'objets, ce que tout PDFium lit (D-061, E4) : une page qui diffère est une révision que ce PdfRenderer ne
 * montre pas de l'original, ou une page que PdfBox a réparée en la copiant. Écrit sans le code du moteur qu'il juge, ni
 * sa copie (`RewrittenCopy`) ni son PdfRenderer (`PdfRendererDocument`) : un juge qui les emprunterait suivrait leurs
 * sabotages.
 */
internal object RevisionTruth {
    /**
     * Les rangs, à partir de 0, des pages de [file] que PdfRenderer dessine autrement depuis l'original et depuis sa
     * copie, écrite sous [copy]. [password] ouvre l'un et l'autre : l'original par `LoadParams`, à partir de l'API 35
     * seulement (vide : aucun). Une page que l'un charge et l'autre non diffère, comme une page que l'un compte en trop.
     */
    fun differingPages(file: File, password: String, copy: File): Set<Int> {
        PDDocument.load(file, password, MemoryUsageSetting.setupTempFileOnly()).use { document ->
            document.isAllSecurityToBeRemoved = true
            document.save(copy)
        }
        return opened(file, password).use { original ->
            opened(copy, "").use { rewritten ->
                (0 until maxOf(original.pageCount, rewritten.pageCount)).filterTo(HashSet()) { index ->
                    differs(drawn(original, index), drawn(rewritten, index))
                }
            }
        }
    }

    /** Deux dessins diffèrent par leur taille en points, ou par leurs pixels ; un dessin absent n'égale qu'un absent. */
    private fun differs(before: Drawing?, after: Drawing?): Boolean = try {
        if (before == null || after == null) {
            before != after
        } else {
            before.width != after.width || before.height != after.height || !before.image.sameAs(after.image)
        }
    } finally {
        before?.image?.recycle()
        after?.image?.recycle()
    }

    /**
     * La page [index] de [renderer] dessinée sur fond blanc, son plus grand côté sur [FRAME] pixels ; nulle s'il ne la
     * compte pas ou ne la charge pas ([PageTreeCases.loaded]).
     */
    private fun drawn(renderer: PdfRenderer, index: Int): Drawing? {
        if (index >= renderer.pageCount) return null
        return PageTreeCases.loaded(renderer, index) { page ->
            val scale = FRAME.toFloat() / maxOf(page.width, page.height)
            val image = Bitmap.createBitmap(
                maxOf(1, (page.width * scale).roundToInt()),
                maxOf(1, (page.height * scale).roundToInt()),
                Bitmap.Config.ARGB_8888,
            )
            image.eraseColor(Color.WHITE)
            val transform = Matrix().apply { setScale(scale, scale) }
            page.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            Drawing(page.width, page.height, image)
        }
    }

    private fun opened(file: File, password: String): PdfRenderer {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        if (password.isEmpty()) return PdfRenderer(descriptor)
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            "PdfRenderer ne prend un mot de passe qu'à partir de l'API 35"
        }
        return withPassword(descriptor, password)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun withPassword(descriptor: ParcelFileDescriptor, password: String) =
        PdfRenderer(descriptor, LoadParams.Builder().setPassword(password).build())

    /** Une page dessinée : sa taille en points, et son image. */
    private class Drawing(val width: Int, val height: Int, val image: Bitmap)

    /** Le plus grand côté d'un dessin, en pixels : assez pour voir une marque, une rotation, une teinte. */
    private const val FRAME = 256
}
