package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.pdftech.pdf_tech.core.IoDispatcher
import com.pdftech.pdf_tech.core.loadOrFailure
import com.pdftech.pdf_tech.engine.client.InputOpener
import com.pdftech.pdf_tech.engine.client.InputOpening
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Ce qu'un fournisseur dit d'un document : ni l'un ni l'autre n'est sûr, ni même toujours donné. */
data class DocumentInfo(
    /** Sans danger ([FileNames.safe]) ; nul s'il n'en donne pas. */
    val name: String?,
    /** Annoncée, jamais vérifiée : à montrer, pas à croire. */
    val size: Long?,
)

/**
 * Les documents que l'utilisateur désigne (D-063, C). Seul `content://` s'ouvre, et jamais notre propre fournisseur : un
 * `file://`, ou une URI de lui, reçus d'une autre appli feraient lire nos fichiers privés par notre main.
 */
@Singleton
class Documents @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val resolver: ContentResolver = context.contentResolver

    /** Ce que dit le fournisseur de [uri] ; rien s'il ne répond pas, ou si [uri] ne s'ouvre pas ici. */
    suspend fun describe(uri: Uri): DocumentInfo = withContext(io) {
        if (!isForeignContent(uri)) return@withContext NOTHING_SAID
        loadOrFailure { cancellable { signal -> query(uri, signal) } }.getOrNull() ?: NOTHING_SAID
    }

    /** L'ouvreur que le moteur appelle, pour les entrées [uris] d'une demande. Ce qu'il lève d'autre y devient `OPEN_FAILED`. */
    fun opener(uris: Map<InputRef, Uri>): InputOpener = InputOpener { input, cancellation ->
        open(uris.getValue(input), cancellation)
    }

    private fun open(uri: Uri, cancellation: CancellationSignal): InputOpening = try {
        val descriptor = if (isForeignContent(uri)) openToRead(uri, cancellation) else null
        descriptor?.let(InputOpening::Opened) ?: InputOpening.Unavailable(InputProblem.OPEN_FAILED)
    } catch (expected: FileNotFoundException) {
        InputOpening.Unavailable(InputProblem.NOT_FOUND)
    } catch (expected: SecurityException) {
        InputOpening.Unavailable(InputProblem.ACCESS_LOST)
    }

    /**
     * Chez un fournisseur de documents, `openFileDescriptor` perdrait [cancellation] : en lecture, Android passe par
     * `openTypedAssetFile`, que `DocumentsProvider` sert sans le signal reçu. Un document en ligne continuerait à se
     * télécharger une fois l'outil quitté. Un fournisseur que `isDocumentUri` ne verrait pas ne perd que cela.
     */
    private fun openToRead(uri: Uri, cancellation: CancellationSignal): ParcelFileDescriptor? {
        if (!DocumentsContract.isDocumentUri(context, uri)) return resolver.openFileDescriptor(uri, READ, cancellation)
        val provider = resolver.acquireUnstableContentProviderClient(uri) ?: throw FileNotFoundException("fournisseur absent")
        return provider.use { it.openFile(uri, READ, cancellation) }
    }

    private fun query(uri: Uri, signal: CancellationSignal): DocumentInfo? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null, signal)?.use { row ->
            if (!row.moveToFirst()) return null
            val name = row.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(row::getString)
            val size = row.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !row.isNull(it) }?.let(row::getLong)
            DocumentInfo(name?.let(FileNames::safe), size)
        }

    /** L'autorité peut porter un utilisateur (`10@autorité`) : Android la lit après le dernier `@`, chez le même fournisseur. */
    private fun isForeignContent(uri: Uri): Boolean {
        val authority = uri.authority?.substringAfterLast('@')
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || authority.isNullOrEmpty()) return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName != context.packageName
    }

    /** [call], dont le signal s'annule avec la coroutine : un fournisseur en ligne peut faire attendre des minutes. */
    private suspend fun <T> cancellable(call: (CancellationSignal) -> T): T = suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        waiting.resume(call(signal))
    }

    private companion object {
        const val READ = "r"
        val NOTHING_SAID = DocumentInfo(name = null, size = null)
    }
}
