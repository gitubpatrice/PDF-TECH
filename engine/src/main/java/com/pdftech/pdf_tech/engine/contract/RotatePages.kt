package com.pdftech.pdf_tech.engine.contract

import kotlinx.parcelize.Parcelize

/**
 * Pivoter : toutes les pages de [input] tournent de [rotation], qui s'AJOUTE à la rotation propre de chaque page. La
 * 1.13.7 la remplaçait (inventaire, défaut 13) : une page déjà tournée finissait de travers.
 */
@Parcelize
public data class RotatePages(
    val input: InputRef,
    override val workspace: WorkspaceRef,
    val rotation: Rotation,
) : ToolRequest<Outputs> {
    override val inputs: List<InputRef> get() = listOf(input)

    override val valueType: Class<Outputs> get() = Outputs::class.java
}

/** Dans le sens des aiguilles d'une montre : un quart de tour, un demi-tour, trois quarts (un quart dans l'autre sens). */
public enum class Rotation(public val degrees: Int) {
    QUARTER(90),
    HALF(180),
    THREE_QUARTERS(270),
}
