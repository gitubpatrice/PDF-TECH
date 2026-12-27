package com.pdftech.pdf_tech.data.work

import android.content.Context
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Le seul propriétaire des espaces de travail (R-21 ; D-063, B3) : il en crée un par demande ou par session ([lease]),
 * l'efface quand son bail se ferme, et efface au démarrage ceux qu'une mort a laissés ([purge]). Le moteur, lui, n'en crée
 * ni n'en efface aucun.
 *
 * L'effacement vit dans [scope], la portée de l'appli : quitter l'écran ne le coupe pas. Une tâche abandonnée peut encore
 * écrire dans un espace rendu : ce qui en reste s'efface [busyMillis] plus tard, une fois `:pdf` obéissant ou arrêté.
 */
class WorkFolders(
    private val context: Context,
    private val gate: StartupGate,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val busyMillis: Long,
) {
    /**
     * Un espace neuf et vide, à rendre par la fermeture du bail. Attend la fin de la purge du démarrage. Annulé à l'instant
     * de sa création, il laisse un dossier vide, que la purge suivante emporte.
     *
     * @throws IOException l'espace ne se crée pas (disque plein).
     */
    suspend fun lease(): WorkLease {
        gate.await()
        val workspace = WorkspaceRef(UUID.randomUUID().toString())
        withContext(io) {
            if (!workspace.directoryIn(context).mkdirs()) throw IOException("espace de travail impossible à créer")
        }
        return WorkLease(workspace) { release(workspace.directoryIn(context)) }
    }

    /** Efface tous les espaces : au démarrage, avant que la barrière s'ouvre, donc avant tout bail de cette vie. */
    suspend fun purge() {
        withContext(io) { WorkspaceRef.rootIn(context).listFiles()?.forEach { it.deleteRecursively() } }
    }

    private fun release(directory: File) {
        scope.launch(io) {
            if (directory.deleteRecursively()) return@launch
            delay(busyMillis)
            directory.deleteRecursively()
        }
    }
}

/**
 * Un espace de travail prêté à une demande ou à une session ; fermé, il s'efface. Son nom ne resservant jamais, le refermer
 * n'efface rien d'autre.
 */
class WorkLease internal constructor(val workspace: WorkspaceRef, private val release: () -> Unit) : AutoCloseable {
    override fun close() = release()
}
