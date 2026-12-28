package com.pdftech.pdf_tech.ui.legacy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.uiText
import com.pdftech.pdf_tech.data.legacy.LegacyDocument
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Un travail en cours : [done] documents sur [total]. */
data class LegacyProgress(val done: Int, val total: Int)

/** Ce qu'il y a à dire du dernier travail : ce qui est fait, puis ce qui n'a pas marché. */
data class LegacyReport(val done: List<UiText> = emptyList(), val problem: List<UiText> = emptyList())

/** Les documents de la 1.x (D-065, C et E) : un seul travail à la fois. Quitter l'écran l'arrête, comme « Arrêter ». */
@HiltViewModel
class LegacyViewModel @Inject constructor(private val legacy: LegacyDocuments) : ViewModel() {
    private val working = MutableStateFlow<LegacyProgress?>(null)
    private val said = MutableStateFlow(LegacyReport())
    private var work: Job? = null

    val documents: StateFlow<List<LegacyDocument>?> = legacy.documents

    /** Nul au repos. */
    val progress: StateFlow<LegacyProgress?> = working.asStateFlow()
    val report: StateFlow<LegacyReport> = said.asStateFlow()

    /** Tous, sauf les déchiffrés : ceux-là se déplacent un à un. */
    fun moveAll() = move(documents.value.orEmpty().filterNot(LegacyDocument::isDecrypted))

    fun move(document: LegacyDocument) = move(listOf(document))

    /** Ce qui est déplacé le reste ; celui qui était en route ne laisse rien derrière lui. */
    fun stop() {
        work?.cancel()
    }

    fun delete(document: LegacyDocument) = start(total = 1) {
        val isErased = legacy.delete(document)
        said.value = LegacyReport(problem = if (isErased) emptyList() else listOf(uiText(R.string.legacy_not_deleted)))
    }

    private fun move(chosen: List<LegacyDocument>) = start(chosen.size) {
        val tally = LegacyTally(chosen.size)
        try {
            for ((index, document) in chosen.withIndex()) {
                tally.add(legacy.move(document))
                if (tally.isBlocked) break
                working.value = LegacyProgress(index + 1, chosen.size)
            }
        } finally {
            said.value = tally.report()
        }
    }

    private fun start(total: Int, action: suspend () -> Unit) {
        if (working.value != null) return
        working.value = LegacyProgress(done = 0, total)
        said.value = LegacyReport()
        work = viewModelScope.launch {
            try {
                action()
            } finally {
                working.value = null
            }
        }
    }
}
