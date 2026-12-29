package com.pdftech.pdf_tech.data.browse

import android.content.Context
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.cancelling
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.FileNotFoundException
import javax.inject.Inject

/** Que contient ce lieu ? La seule question de l'écran des fichiers (D-069, 1). Aucun PDF ne s'ouvre pour y répondre. */
class Browser @Inject constructor(
    @ApplicationContext context: Context,
    private val access: StorageAccess,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val phone = PhoneDocuments(context, access)
    private val disk = DiskFolders(context, access)
    private val trees = ProviderFolders(context)

    /**
     * Une réponse, ou plusieurs tant que le fournisseur du lieu cherche encore (D-070, 4). `catch`, et non `loadOrFailure` : ce qui
     * s'arrête chez qui écoute n'est pas une panne du lieu (R-22).
     */
    fun watch(place: Place): Flow<Listing> = flow {
        access.awaitSettings()
        when (place) {
            Place.Phone -> emit(cancelling { phone.list(it) })
            Place.Volumes -> emit(disk.volumes())
            is Place.Disk -> emit(cancelling { disk.list(place.path, it) })
            is Place.Tree -> emitAll(trees.watch(place.address))
        }
    }.catch { emit(refusalOf(it)) }.flowOn(io)

    private fun refusalOf(failure: Throwable): Listing = when (failure) {
        is SecurityException -> Listing.Closed
        // Le second : ce que répond un fournisseur à l'adresse d'un dossier parti, faute de le trouver sous l'arbre confié.
        is FileNotFoundException, is IllegalArgumentException -> Listing.Gone
        is Exception -> Listing.Failed
        else -> throw failure
    }
}
