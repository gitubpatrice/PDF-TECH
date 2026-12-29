package com.pdftech.pdf_tech.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.data.legacy.LegacyOffer
import com.pdftech.pdf_tech.data.outputs.InterruptedPublication
import com.pdftech.pdf_tech.data.outputs.SuspendedReplacement
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Ce qui attend une réponse ou une lecture : remplacements et publications coupés, documents de la 1.x. */
internal class Waiting(
    val interrupted: List<InterruptedPublication>,
    val suspended: List<SuspendedReplacement>,
    val answers: Map<String, RescueAnswer>,
    val legacy: LegacyOffer?,
)

@Composable
internal fun waitingFor(model: HomeViewModel): Waiting {
    val interrupted by model.publications.collectAsStateWithLifecycle()
    val suspended by model.suspended.collectAsStateWithLifecycle()
    val answers by model.answers.collectAsStateWithLifecycle()
    val legacy by model.legacyOffer.collectAsStateWithLifecycle()
    return Waiting(interrupted, suspended, answers, legacy)
}

/** Ce que l'appli demande avant tout le reste. */
internal fun LazyListScope.questions(waiting: Waiting, model: HomeViewModel) {
    items(waiting.suspended, key = SuspendedReplacement::id) { replacement ->
        val id = replacement.id
        val actions = RescueActions({ model.restore(id) }, { model.save(id, it) }, { model.delete(id) })
        RescueCard(replacement, waiting.answers[id], actions)
    }
    items(waiting.interrupted, key = InterruptedPublication::id) { InterruptedCard(it, onRead = { model.dismiss(it.id) }) }
}

/** Ce qui est enregistré, et ce qui est peut-être tronqué : l'utilisateur seul peut en juger, et décider. */
@Composable
private fun InterruptedCard(publication: InterruptedPublication, onRead: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(Spacing.gap), verticalArrangement = Arrangement.spacedBy(Spacing.gap)) {
        Text(stringResource(R.string.interrupted_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.interrupted_count, publication.published, publication.expected))
        if (publication.incomplete.isNotEmpty()) {
            Text(stringResource(R.string.interrupted_incomplete, publication.incomplete.joinToString()))
        }
        TextButton(onClick = onRead, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_understood))
        }
    }
}
