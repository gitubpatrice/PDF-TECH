package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.outputs.PublishedFile
import com.pdftech.pdf_tech.engine.contract.Failure
import com.pdftech.pdf_tech.engine.contract.JobEvent
import com.pdftech.pdf_tech.engine.contract.PlanTerms
import com.pdftech.pdf_tech.engine.contract.Refusal

/** Où en est un outil (D-063, F1 et F8) : ce que [ToolRun] fait, et que son écran montre. */
sealed interface ToolState {
    /** Les réglages sous la main ; [problem], ce qui a arrêté l'essai précédent. */
    data class Ready(val problem: ToolProblem? = null) : ToolState

    /** Un travail en route, que quitter l'écran abandonnerait. */
    sealed interface Working : ToolState

    data object Checking : Working

    data class Running(val progress: JobEvent.Progress?) : Working

    data object Publishing : Working

    /** Annulé, mais pas encore arrêté : la porte retire peut-être ce qu'elle avait créé. */
    data object Cancelling : Working

    /** Ce que le travail coûtera, à accepter ; [changed] si le document n'est plus celui de la vérification précédente. */
    data class Consent(val terms: PlanTerms, val changed: Boolean) : ToolState

    /**
     * La sortie est faite, et s'appelle [name] : [saved], où elle est enregistrée, si elle l'est ; [problem], ce qui a empêché
     * le dernier enregistrement.
     */
    data class Finished(val name: String, val saved: Saved?, val problem: PublishResult.NotPublished?) : ToolState
}

/** Les fichiers enregistrés, et où. */
data class Saved(val files: List<PublishedFile>, val destination: Destination)

/** Ce qui a arrêté un essai avant toute sortie. */
sealed interface ToolProblem {
    data class Refused(val reasons: List<Refusal>) : ToolProblem

    data class Failed(val failure: Failure) : ToolProblem
}
