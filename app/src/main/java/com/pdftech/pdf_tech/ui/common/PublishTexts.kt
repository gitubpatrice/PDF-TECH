package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult

// Les codes de la porte, dits à l'utilisateur (R-23) ; ceux du moteur sont dans EngineTexts.kt.

/** Ce qu'il faut dire d'une sortie qui n'est pas publiée : que rien ne l'est, pourquoi, et ce qui en reste. */
fun PublishResult.NotPublished.texts(): List<UiText> {
    val rest = when {
        left.isEmpty() -> null
        unrestored -> R.string.not_saved_unrestored
        else -> R.string.not_saved_left
    }
    return listOfNotNull(uiText(R.string.not_saved), problem.text(), rest?.let { uiText(it, left.joinToString()) })
}

private fun PublishProblem.text(): UiText = when (this) {
    PublishProblem.NoRoom -> uiText(R.string.failure_storage_full)
    PublishProblem.AccessLost -> uiText(R.string.publish_access_lost)
    PublishProblem.DestinationMissing -> uiText(R.string.publish_destination_missing)
    PublishProblem.NameRefused -> uiText(R.string.publish_name_refused)
    PublishProblem.AlreadyThere -> uiText(R.string.publish_already_there)
    PublishProblem.InUse -> uiText(R.string.publish_in_use)
    PublishProblem.Other -> uiText(R.string.publish_other)
}
