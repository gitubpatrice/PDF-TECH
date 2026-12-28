package com.pdftech.pdf_tech.ui.legacy

import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.quantityText
import com.pdftech.pdf_tech.data.legacy.LegacyMove
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.ui.common.texts

/** Le compte d'un déplacement, document après document, et ce qu'il y a à en dire. */
internal class LegacyTally {
    private var moved = 0
    private var copied = 0
    private var refused = 0
    private var refusal: PublishResult.NotPublished? = null

    /** Le dernier refus vaudrait pour tous les suivants : inutile de continuer (D-065, C4). */
    val isBlocked: Boolean get() = refusal?.problem in FOR_ALL

    fun add(move: LegacyMove) {
        when (move) {
            LegacyMove.Moved -> moved++
            LegacyMove.Copied -> copied++
            is LegacyMove.Refused -> {
                refusal = move.reason
                refused++
            }
        }
    }

    fun report() = LegacyReport(
        done = if (moved > 0) listOf(quantityText(R.plurals.legacy_moved, moved)) else emptyList(),
        problem = buildList {
            if (copied > 0) add(quantityText(R.plurals.legacy_copied, copied))
            refusal?.let { addAll(it.texts(missed = quantityText(R.plurals.legacy_refused, refused))) }
        },
    )

    private companion object {
        val FOR_ALL = setOf(PublishProblem.NoRoom, PublishProblem.AccessLost, PublishProblem.DestinationMissing)
    }
}
