package com.pdftech.pdf_tech.testing

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.annotation.RequiresApi
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry

/** Le fournisseur d'essai ([FickleProvider]) et ses commandes ([FickleControls]), vus du test, qui tourne dans l'appli. */
class FickleDocuments(private val resolver: ContentResolver) {
    private val tests = InstrumentationRegistry.getInstrumentation().context.packageName

    val authority = "$tests.documents"

    init {
        awaitOwnStartup(ApplicationProvider.getApplicationContext())
        // Ce qu'un parcours de bout en bout a laissé dans les vrais récents de l'appli : ils tiennent leurs documents.
        resolver.persistedUriPermissions.map { it.uri }.filter { it.authority == authority }.forEach {
            resolver.releasePersistableUriPermission(it, READ_AND_WRITE)
        }
    }

    /** Le dossier que rendrait le sélecteur, permission comprise. */
    val tree: Uri = DocumentsContract.buildTreeDocumentUri(authority, FickleProvider.ROOT)

    fun mood(mood: FickleProvider.Mood) = call("mood", mood.name)

    fun clear() {
        call("clear")
        mood(FickleProvider.Mood.Obliging)
    }

    /** Donne à l'appli la permission sur le dossier. */
    fun grantTree(): Uri = tree.also { call("grant", it.toString()) }

    /** Le document [name], qui contient [bytes], et la permission que donnerait le sélecteur, ou de lire seulement. */
    fun document(name: String, bytes: ByteArray = ByteArray(0), canWrite: Boolean = true): Uri {
        call("put", name, Bundle().apply { putByteArray("bytes", bytes) })
        val document = DocumentsContract.buildDocumentUri(authority, name)
        call(if (canWrite) "grant" else "grantRead", document.toString())
        return document
    }

    /** Le contenu du document [name] ; nul s'il n'existe pas. */
    fun read(name: String): ByteArray? = call("read", name)?.getByteArray("bytes")

    /** Un PDF d'une autre appli dans les téléchargements, prêté pour cette fois. À rendre par [unshare]. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun shared(name: String, bytes: ByteArray): Uri {
        val answer = call("share", name, Bundle().apply { putByteArray("bytes", bytes) })
        return checkNotNull(BundleCompat.getParcelable(checkNotNull(answer), "document", Uri::class.java))
    }

    fun unshare(document: Uri) {
        call("unshare", document.toString())
    }

    private fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        resolver.call(Uri.parse("content://$tests.controls"), method, arg, extras)

    private companion object {
        const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
