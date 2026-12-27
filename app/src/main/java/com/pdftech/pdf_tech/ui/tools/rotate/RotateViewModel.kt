package com.pdftech.pdf_tech.ui.tools.rotate

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pdftech.pdf_tech.engine.contract.RotatePages
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.ui.common.DocumentTool
import com.pdftech.pdf_tech.ui.common.DocumentTools
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Pivoter : la rotation à ajouter à toutes les pages. */
@HiltViewModel
class RotateViewModel @Inject constructor(private val saved: SavedStateHandle, tools: DocumentTools) : ViewModel() {
    val tool: DocumentTool = tools.create(viewModelScope, saved)
    val rotation: StateFlow<Rotation> = saved.getStateFlow(ROTATION, Rotation.QUARTER)

    init {
        addCloseable(tool)
    }

    fun turn(rotation: Rotation) {
        saved[ROTATION] = rotation
    }

    fun start(suffix: String) = tool.start(suffix) { input, workspace, passwords ->
        RotatePages(input, workspace, rotation.value, passwords)
    }

    private companion object {
        const val ROTATION = "rotation"
    }
}
