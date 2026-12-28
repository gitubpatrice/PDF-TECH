package com.pdftech.pdf_tech.testing

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyFolders
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.DocumentClaims
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishTarget
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.io.File

/** Les documents d'une 1.x dans un dossier à part, nommé [name], et l'appli devant eux : elle les publie pour de vrai. */
class LegacyRoom(private val context: Context, name: String) : AutoCloseable {
    private val root = File(context.cacheDir, name)
    private val scope = CoroutineScope(Dispatchers.IO)
    val outputs = File(root, "app_flutter")
    val data: DataStore<Preferences>

    init {
        root.deleteRecursively()
        data = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(root, "test.preferences_pb") })
    }

    /** Le fichier [name] parmi les résultats de la 1.x. */
    fun write(name: String, content: ByteArray): File =
        File(outputs, name).apply { parentFile!!.mkdirs() }.apply { writeBytes(content) }

    /** L'appli, à neuf : ce qu'elle a retenu est dans [data]. */
    internal fun documents(
        cipher: RecentsCipher = RecentsCipher(),
        reread: (Uri) -> FileFingerprint = ChosenDocuments(context)::fingerprintOf,
    ): LegacyDocuments {
        val targets = PublishTargets(context, DocumentClaims(), suspended = {})
        return documents(publisherTo(targets::open, reread), cipher)
    }

    /** L'appli, dont aucune publication n'aboutit : [refusal] à chaque fois. */
    fun documentsRefused(refusal: () -> Exception): LegacyDocuments =
        documents(publisherTo({ _, _, _ -> throw refusal() }, reread = { error("rien n'est publié") }), RecentsCipher())

    private fun documents(publisher: OutputPublisher, cipher: RecentsCipher) = LegacyDocuments(
        folders = LegacyFolders({ listOf(outputs) }, File(root, "files/legacy")),
        publisher = publisher,
        recents = RecentDocuments(data, RecentsEntry(cipher), Dispatchers.IO, scope),
        data = data,
        io = Dispatchers.IO,
        scope = scope,
    )

    private fun publisherTo(
        targetOf: (Destination, Int, CancellationSignal) -> PublishTarget,
        reread: (Uri) -> FileFingerprint,
    ) = OutputPublisher(
        gate = StartupGate().apply { open() },
        io = Dispatchers.IO,
        targetOf = targetOf,
        reread = reread,
        fileOf = { _, _ -> error("rien ne vient du moteur") },
    )

    override fun close() {
        scope.cancel()
        root.deleteRecursively()
    }
}
