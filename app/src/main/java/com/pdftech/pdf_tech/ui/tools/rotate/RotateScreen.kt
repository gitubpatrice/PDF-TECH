package com.pdftech.pdf_tech.ui.tools.rotate

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.engine.contract.Rotation
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.common.ToolScaffold

@Composable
fun RotateScreen(onBack: () -> Unit, model: RotateViewModel = hiltViewModel()) {
    val rotation by model.rotation.collectAsStateWithLifecycle()
    val suffix = stringResource(R.string.rotate_output_suffix)
    ToolScaffold(ToolCatalog.Rotate, model.tool, onStart = { model.start(suffix) }, onBack = onBack) {
        Text(stringResource(R.string.rotate_choice), style = MaterialTheme.typography.titleMedium)
        RotationChoice(rotation, onChoose = model::turn)
        Text(stringResource(R.string.rotate_explained), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun RotationChoice(chosen: Rotation, onChoose: (Rotation) -> Unit) = SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
    Rotation.entries.forEachIndexed { index, rotation ->
        SegmentedButton(
            selected = rotation == chosen,
            onClick = { onChoose(rotation) },
            shape = SegmentedButtonDefaults.itemShape(index, Rotation.entries.size),
        ) { Text(stringResource(rotation.label)) }
    }
}

@get:StringRes
private val Rotation.label: Int
    get() = when (this) {
        Rotation.QUARTER -> R.string.rotate_right
        Rotation.HALF -> R.string.rotate_half
        Rotation.THREE_QUARTERS -> R.string.rotate_left
    }
