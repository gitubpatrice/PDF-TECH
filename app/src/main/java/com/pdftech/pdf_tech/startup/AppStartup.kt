package com.pdftech.pdf_tech.startup

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.pdftech.pdf_tech.core.AppProcess
import com.pdftech.pdf_tech.core.AppScope
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.outputs.InterruptedPublications
import com.pdftech.pdf_tech.data.outputs.InterruptedReplacements
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.work.WorkFolders
import com.pdftech.pdf_tech.engine.client.Engine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ce que l'appli fait en démarrant (R-21 ; D-063, B4), devant la barrière [gate] : arrêter un `:pdf` resté d'une vie
 * précédente, qui écrirait encore ; relever les publications et les remplacements qu'une mort a coupés ; purger les
 * espaces de travail. Rien que du rapide. Derrière elle seulement, sur ce relevé figé, retirer ce qu'ils ont laissé, ou
 * le remettre : les fournisseurs à qui il faut parler peuvent être lents, ou muets.
 *
 * En tâche de fond : l'écran n'attend pas, seul un outil qui commence attend. Chaque étape court quoi que donnent les
 * autres, et la barrière s'ouvre quoi qu'il arrive : un nettoyage manqué se refait au démarrage suivant, une appli fermée
 * ne sert à personne.
 */
@Singleton
class AppStartup @Inject constructor(
    @param:ApplicationContext private val context: Context,
    internal val gate: StartupGate,
    private val folders: WorkFolders,
    private val publications: InterruptedPublications,
    private val replacements: InterruptedReplacements,
    private val recents: RecentDocuments,
    @param:AppScope private val scope: CoroutineScope,
) {
    /** Tout ce que le démarrage fait, jusqu'aux suites. */
    @VisibleForTesting
    internal var work: Job? = null
        private set

    /**
     * Une fois par vie de l'appli, au plus tôt. [process] est celui qui tourne : inconnu, il ouvre la barrière sans rien
     * effacer.
     */
    fun begin(process: AppProcess) {
        work = scope.launch {
            val sequels = mutableListOf<suspend () -> Unit>()
            try {
                if (process == AppProcess.Main) {
                    startupStep("arrêt d'un moteur orphelin") { Engine.stopOrphan(context) }
                    val published = startupStep("relevé des publications interrompues") { publications.survey() }
                    val replaced = startupStep("relevé des remplacements interrompus") { replacements.survey() }
                    // Un relevé manqué ferait passer pour oubliée la permission d'un document à reprendre. Derrière la
                    // barrière : il faut lire les récents, et un Keystore muet ne l'ouvrirait jamais (D-066, C4).
                    if (published != null && replaced != null) sequels += recents::giveBackForgottenAccess
                    published?.let { sequels += { publications.settle(it) } }
                    replaced?.let { sequels += { replacements.settle(it) } }
                    startupStep("purge des espaces de travail") { folders.purge() }
                }
            } finally {
                gate.open()
            }
            // Chacune à part : un fournisseur muet retiendrait sinon la carte d'un document à remettre.
            sequels.forEach { sequel -> launch { startupStep("suite de ce qui a été interrompu", sequel) } }
        }
    }
}
