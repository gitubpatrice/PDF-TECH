package com.pdftech.pdf_tech.engine.overlay

import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.util.Matrix

/**
 * Où peindre l'apparence d'une annotation (ISO 32000-1, §12.5.5 ; D-062, D.4) : la `/BBox` de sa forme, passée par la
 * `/Matrix` de celle-ci, donne un rectangle ; la matrice rendue l'étire exactement sur le `/Rect` de l'annotation. Peinte
 * sous elle (`cm`, puis `Do`, qui applique lui-même la `/Matrix`), l'apparence tombe là où tout lecteur la montre.
 */
internal object AppearancePlacement {
    /**
     * La matrice qui pose sur [rect] une forme de boîte [box] et de matrice [form]. Nulle si l'une des deux aires l'est, ou
     * si un nombre du fichier n'en laisse pas de finie : il n'y a rien à peindre.
     */
    fun matrix(rect: PDRectangle, box: PDRectangle, form: Matrix): Matrix? {
        val corners = listOf(
            box.lowerLeftX to box.lowerLeftY,
            box.upperRightX to box.lowerLeftY,
            box.lowerLeftX to box.upperRightY,
            box.upperRightX to box.upperRightY,
        )
        val across = corners.map { (x, y) -> form.scaleX * x + form.shearX * y + form.translateX }
        val upwards = corners.map { (x, y) -> form.shearY * x + form.scaleY * y + form.translateY }
        val scaleX = rect.width / (across.max() - across.min())
        val scaleY = rect.height / (upwards.max() - upwards.min())
        val dx = rect.lowerLeftX - across.min() * scaleX
        val dy = rect.lowerLeftY - upwards.min() * scaleY
        val drawn = listOf(scaleX, scaleY, dx, dy).all(Float::isFinite) && scaleX > 0 && scaleY > 0
        return if (drawn) Matrix(scaleX, 0f, 0f, scaleY, dx, dy) else null
    }
}
