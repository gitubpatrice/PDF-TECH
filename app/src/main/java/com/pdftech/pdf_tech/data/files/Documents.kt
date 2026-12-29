package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.cancelling
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Les documents que l'utilisateur désigne (D-063, C ; D-066, A). D'une adresse, seul `content://` s'ouvre, et jamais notre
 * propre fournisseur : un `file://`, ou une URI de lui, reçus d'une autre appli feraient lire nos fichiers privés par notre
 * main. Un fichier ne s'ouvre que désigné comme tel, par nos listes.
 */
@Singleton
class Documents @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * Le document que désigne [address], reçue d'une autre appli ; nul si elle n'en désigne pas un à elle. Refuser à
     * l'ouverture ne suffirait pas : une adresse de notre fournisseur, qu'elle aurait forgée, se prêterait ensuite avec notre
     * droit ([lend] ; D-068, 2).
     */
    fun received(address: Uri): DocumentRef.Provider? = if (isForeignContent(address)) DocumentRef.Provider(address) else null

    /** Ce qui se sait de [ref] ; rien si son fournisseur ne répond pas, ou s'il ne s'ouvre pas ici. */
    suspend fun describe(ref: DocumentRef): DocumentInfo = withContext(io) {
        loadOrFailure {
            when (ref) {
                is DocumentRef.Provider -> describeForeign(ref.address)
                is DocumentRef.Local -> describeLocal(File(ref.path))
            }
        }.getOrNull() ?: NOTHING_SAID
    }

    /** L'ouvreur que le moteur appelle, pour les entrées [refs] d'une demande. Ce qu'il lève d'autre y devient `OPEN_FAILED`. */
    fun opener(refs: Map<InputRef, DocumentRef>): InputOpener = InputOpener { input, cancellation ->
        when (val ref = refs.getValue(input)) {
            is DocumentRef.Provider -> openForeign(ref.address, cancellation)
            is DocumentRef.Local -> openLocal(File(ref.path))
        }
    }

    /**
     * L'adresse où une autre appli lira [ref], si on la lui prête ; nul s'il ne se prête pas : un document de la 1.x encore
     * privé, qui se déplace d'abord (D-066, F4).
     */
    fun lend(ref: DocumentRef): Uri? = when (ref) {
        is DocumentRef.Provider -> ref.address
        is DocumentRef.Local -> try {
            context.lentAddressOf(File(ref.path))
        } catch (expected: IllegalArgumentException) {
            null
        }
    }

    private suspend fun describeForeign(uri: Uri): DocumentInfo? {
        if (!isForeignContent(uri)) return null
        return cancelling { signal -> context.describeProviderFile(uri, signal) }
    }

    private fun describeLocal(file: File): DocumentInfo? =
        if (file.isFile) DocumentInfo(FileNames.safe(file.name), file.length()) else null

    private fun openForeign(uri: Uri, cancellation: CancellationSignal): InputOpening = try {
        if (isForeignContent(uri)) {
            InputOpening.Opened(context.openProviderFile(uri, READ, cancellation))
        } else {
            InputOpening.Unavailable(InputProblem.OPEN_FAILED)
        }
    } catch (expected: FileNotFoundException) {
        InputOpening.Unavailable(InputProblem.NOT_FOUND)
    } catch (expected: SecurityException) {
        InputOpening.Unavailable(InputProblem.ACCESS_LOST)
    }

    /** Android dit « introuvable » d'un fichier qu'il ne laisse plus lire : s'il est là, c'est l'accès qui est perdu. */
    private fun openLocal(file: File): InputOpening = try {
        InputOpening.Opened(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
    } catch (expected: FileNotFoundException) {
        InputOpening.Unavailable(if (file.exists()) InputProblem.ACCESS_LOST else InputProblem.NOT_FOUND)
    }

    /** L'autorité peut porter un utilisateur (`10@autorité`) : Android la lit après le dernier `@`, chez le même fournisseur. */
    private fun isForeignContent(uri: Uri): Boolean {
        val authority = uri.authority?.substringAfterLast('@')
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || authority.isNullOrEmpty()) return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName != context.packageName
    }

    private companion object {
        const val READ = "r"
        val NOTHING_SAID = DocumentInfo(name = null, size = null)
    }
}
