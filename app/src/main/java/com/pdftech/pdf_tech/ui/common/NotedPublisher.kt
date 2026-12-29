package com.pdftech.pdf_tech.ui.common

import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.NamedOutput
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishResult
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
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
     */
    suspend fun publish(workspace: WorkspaceRef, outputs: List<NamedOutput>, destination: Destination): PublishResult =
        withContext(io) {
            val chosen = (destination as? Destination.ChosenDocument)?.uri
            chosen?.let(access::hold)
            try {
                val result = publisher.publish(workspace, outputs, destination)
                (result as? PublishResult.Published)?.files?.singleOrNull()?.let { recents.add(it.ref) }
                result
            } finally {
                chosen?.let(access::letGo)
            }
        }
}
