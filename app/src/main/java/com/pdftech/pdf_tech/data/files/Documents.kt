package com.pdftech.pdf_tech.data.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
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
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Les documents que l'utilisateur désigne (D-063, C). Seul `content://` s'ouvre, et jamais notre propre fournisseur : un
 * `file://`, ou une URI de lui, reçus d'une autre appli feraient lire nos fichiers privés par notre main.
 */
@Singleton
class Documents @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Ce que dit le fournisseur de [uri] ; rien s'il ne répond pas, ou si [uri] ne s'ouvre pas ici. */
    suspend fun describe(uri: Uri): DocumentInfo = withContext(io) {
        if (!isForeignContent(uri)) return@withContext NOTHING_SAID
        loadOrFailure { cancelling { signal -> context.describeProviderFile(uri, signal) } }.getOrNull() ?: NOTHING_SAID
    }

    /** L'ouvreur que le moteur appelle, pour les entrées [uris] d'une demande. Ce qu'il lève d'autre y devient `OPEN_FAILED`. */
    fun opener(uris: Map<InputRef, Uri>): InputOpener = InputOpener { input, cancellation ->
        open(uris.getValue(input), cancellation)
    }

    private fun open(uri: Uri, cancellation: CancellationSignal): InputOpening = try {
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
