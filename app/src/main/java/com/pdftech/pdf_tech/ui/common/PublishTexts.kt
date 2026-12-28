package com.pdftech.pdf_tech.ui.common

import androidx.annotation.StringRes
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.outputs.PublishProblem
import com.pdftech.pdf_tech.data.outputs.PublishResult

// Les codes de la porte, dits à l'utilisateur (R-23) ; ceux du moteur sont dans EngineTexts.kt.

/** Ce qui a manqué au dernier enregistrement ; vide si rien. Un fichier enregistré avant lui l'est toujours. */
internal fun ToolState.Finished.problemTexts(): List<UiText> =
    problem?.texts(missed = if (saved == null) R.string.not_saved else R.string.not_saved_elsewhere).orEmpty()

/** Ce que l'on perd à quitter ce travail : un enregistrement commencé, lui, va parfois au bout (D-063, D3). */
@get:StringRes
internal val ToolState.Working.leavingText: Int
    get() = when (this) {
        ToolState.Checking, is ToolState.Running -> R.string.leave_text
        ToolState.Publishing, ToolState.Cancelling -> R.string.leave_text_saving
    }

/** Ce qu'il faut dire d'une sortie qui n'est pas publiée : [missed], qui dit ce qui manque, pourquoi, et ce qui en reste. */
fun PublishResult.NotPublished.texts(@StringRes missed: Int): List<UiText> = texts(uiText(missed))

fun PublishResult.NotPublished.texts(missed: UiText): List<UiText> {
    val rest = when {
        left.isEmpty() -> null
        unrestored -> R.string.not_saved_unrestored
        else -> R.string.not_saved_left
    }
    return listOfNotNull(missed, problem.text(), rest?.let { uiText(it, left.joinToString()) })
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
