package com.pdftech.pdf_tech.testing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Les données de l'appli, à part et vides, pour un seul test. Le fichier a un nom neuf à chaque fois : DataStore en refuse un
 * qu'une autre instance tient, et une portée annulée ne le rend pas aussitôt, si bien que le test suivant s'y heurterait
 * parfois.
 */
class TestStore(context: Context) : AutoCloseable {
    val scope = CoroutineScope(Dispatchers.IO)
    val file = File(context.cacheDir, "essai-${UUID.randomUUID()}.preferences_pb")
    private val kept = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })

    /** Le disque est plein : il se lit encore, et n'écrit plus. */
    @Volatile
    var refusesWrites = false

    val data: DataStore<Preferences> = object : DataStore<Preferences> by kept {
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            if (refusesWrites) throw IOException("disque plein")
            return kept.updateData(transform)
        }
    }

    override fun close() {
        scope.cancel()
        file.delete()
    }
}
