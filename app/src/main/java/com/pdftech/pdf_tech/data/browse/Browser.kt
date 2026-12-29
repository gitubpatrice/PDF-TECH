package com.pdftech.pdf_tech.data.browse

import android.content.Context
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.cancelling
import com.pdftech.pdf_tech.core.loadOrFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Que contient ce lieu ? La seule question de l'écran des fichiers (D-069, 1). Aucun PDF ne s'ouvre pour y répondre. */
class Browser @Inject constructor(
    @ApplicationContext context: Context,
    access: StorageAccess,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val phone = PhoneDocuments(context, access)
    private val disk = DiskFolders(context, access)
    private val trees = ProviderFolders(context)

    suspend fun list(place: Place): Listing = withContext(io) {
        loadOrFailure {
            cancelling { signal ->
                when (place) {
                    Place.Phone -> phone.list(signal)
                    Place.Volumes -> disk.volumes()
                    is Place.Disk -> disk.list(place.path, signal)
                    is Place.Tree -> trees.list(place.address, signal)
                }
            }
        }.getOrElse { if (it is SecurityException) Listing.Closed else Listing.Gone }
    }
}
