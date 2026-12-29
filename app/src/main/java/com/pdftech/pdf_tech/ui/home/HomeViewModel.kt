package com.pdftech.pdf_tech.ui.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyOffer
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.InterruptedPublication
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import com.pdftech.pdf_tech.data.outputs.InterruptedReplacements
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.outputs.SuspendedReplacement
import com.pdftech.pdf_tech.ui.common.texts
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Où en est la réponse à un document en suspens : [busy] tant qu'elle s'exécute, [problem] ce qu'il en reste à dire. */
data class RescueAnswer(val busy: Boolean, val problem: List<UiText> = emptyList())

/** Ce qui attend une réponse à l'accueil : un enregistrement coupé en route, et les documents de la 1.x. */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val interrupted: InterruptedPublications,
    private val replacements: InterruptedReplacements,
    private val publisher: OutputPublisher,
    private val legacy: LegacyDocuments,
) : ViewModel() {
    private val given = MutableStateFlow(emptyMap<String, RescueAnswer>())

    val publications: StateFlow<List<InterruptedPublication>> = interrupted.publications
    val suspended: StateFlow<List<SuspendedReplacement>> = replacements.suspended

    /** Par document en suspens ; absent tant que l'utilisateur n'a rien répondu. */
    val answers: StateFlow<Map<String, RescueAnswer>> = given.asStateFlow()

    /** Les documents de la 1.x qui attendent ; nul s'il n'y en a pas. */
    val legacyOffer: StateFlow<LegacyOffer?> = legacy.offer

    fun postponeLegacy() {
        viewModelScope.launch { legacy.postpone() }
    }

    fun dismiss(id: String) {
        viewModelScope.launch { interrupted.dismiss(id) }
    }

    fun restore(id: String) = answer(id) {
        if (replacements.restore(id)) emptyList() else listOf(uiText(R.string.rescue_not_restored))
    }

    /**
     * Enregistre la copie dans [document], par la porte, comme toute sortie ; elle ne s'oublie qu'une fois relue là. Hors des récents :
     * l'utilisateur la met à l'abri, il ne travaille pas dessus.
     */
    fun save(id: String, document: Uri) = answer(id) {
        when (val result = publisher.publish(replacements.copy(id), Destination.ChosenDocument(document))) {
            is PublishResult.NotPublished -> result.texts(missed = R.string.rescue_not_saved)
            is PublishResult.Published ->
                if (replacements.forgetOnceIn(document, id)) emptyList() else listOf(uiText(R.string.rescue_handed_over))
        }
    }

    fun delete(id: String) = answer(id) {
        replacements.delete(id)
        emptyList()
    }

    /** Une réponse à la fois par document : [work] rend ce qu'il en reste à dire. */
    private fun answer(id: String, work: suspend () -> List<UiText>) {
        if (given.value[id]?.busy == true) return
        given.update { it + (id to RescueAnswer(busy = true)) }
        viewModelScope.launch {
            val problem = work()
            given.update { it + (id to RescueAnswer(busy = false, problem)) }
        }
    }
}
