package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.toTheEnd
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Inject

/** La porte, pour un outil : ce qu'elle publie se retrouve dans les récents (D-067, 6). */
class NotedPublisher @Inject constructor(
    private val publisher: OutputPublisher,
    private val access: DocumentAccess,
    private val recents: RecentDocuments,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * Le document choisi se tient jusqu'à son entrée dans les récents : la porte lâche le sien en finissant, et jusqu'à
     * Android 10, une permission rendue ne se reprend pas. Plusieurs sorties n'y entrent pas : leur dossier se retrouve.
     *
     * Seule la porte entend l'annulation, et sait quand il est trop tard : son résultat passe alors tel quel (D-070, 1).
     */
    suspend fun publish(workspace: WorkspaceRef, outputs: List<NamedOutput>, destination: Destination): PublishResult {
        val chosen = (destination as? Destination.ChosenDocument)?.uri
        toTheEnd(io) { chosen?.let(access::hold) }
        return try {
            val result = publisher.publish(workspace, outputs, destination)
            val single = (result as? PublishResult.Published)?.files?.singleOrNull()
            toTheEnd(io) { single?.let { recents.add(it.ref) } }
            result
        } finally {
            toTheEnd(io) { chosen?.let(access::letGo) }
        }
    }
}
