package com.pdftech.pdf_tech.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.UiText
import com.pdftech.pdf_tech.core.resolve
import com.pdftech.pdf_tech.data.legacy.LegacyOffer
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Les documents de la 1.x qui attendent (D-065, E1) : proposés une fois, puis seulement rappelés. */
@Composable
internal fun LegacyOfferCard(offer: LegacyOffer, onSee: () -> Unit, onLater: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        Text(stringResource(R.string.legacy_title), style = MaterialTheme.typography.titleMedium)
        Text(countOf(offer))
        if (!offer.isPostponed) Text(stringResource(R.string.legacy_explained))
        Row(Modifier.align(Alignment.End), Arrangement.spacedBy(Spacing.gap)) {
            if (offer.isPostponed) {
                TextButton(onClick = onSee) { Text(stringResource(R.string.legacy_see)) }
            } else {
                TextButton(onClick = onLater) { Text(stringResource(R.string.legacy_later)) }
                Button(onClick = onSee) { Text(stringResource(R.string.legacy_see)) }
            }
        }
    }
}

@Composable
private fun countOf(offer: LegacyOffer): String =
    pluralStringResource(R.plurals.legacy_count, offer.count, offer.count, UiText.Size(offer.sizeBytes).resolve())
