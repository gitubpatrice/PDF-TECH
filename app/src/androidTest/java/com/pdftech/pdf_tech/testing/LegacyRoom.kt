package com.pdftech.pdf_tech.testing

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.pdftech.pdf_tech.core.StartupGate
import com.pdftech.pdf_tech.data.files.DocumentAccess
import com.pdftech.pdf_tech.data.legacy.LegacyDocuments
import com.pdftech.pdf_tech.data.legacy.LegacyFolders
import com.pdftech.pdf_tech.data.outputs.ChosenDocuments
import com.pdftech.pdf_tech.data.outputs.Destination
import com.pdftech.pdf_tech.data.outputs.OutputPublisher
import com.pdftech.pdf_tech.data.outputs.PublishTarget
import com.pdftech.pdf_tech.data.outputs.PublishTargets
import com.pdftech.pdf_tech.data.recents.RecentDocuments
import com.pdftech.pdf_tech.data.recents.RecentsCipher
import com.pdftech.pdf_tech.data.recents.RecentsEntry
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import kotlinx.coroutines.Dispatchers
import java.io.File

/** Les documents d'une 1.x dans un dossier à part, nommé [name], et l'appli devant eux : elle les publie pour de vrai. */
class LegacyRoom(private val context: Context, name: String) : AutoCloseable {
    private val root = File(context.cacheDir, name)
    private val store = TestStore(context)
    val outputs = File(root, "app_flutter")
    val data = store.data

    init {
        root.deleteRecursively()
    }

    /** Le fichier [name] parmi les résultats de la 1.x. */
    fun write(name: String, content: ByteArray): File =
        File(outputs, name).apply { parentFile!!.mkdirs() }.apply { writeBytes(content) }

    /** L'appli, à neuf : ce qu'elle a retenu est dans [data]. */
    internal fun documents(
        cipher: RecentsCipher = RecentsCipher(),
        reread: (Uri) -> FileFingerprint = ChosenDocuments(context)::fingerprintOf,
    ): LegacyDocuments {
        val targets = PublishTargets(context, newClaims(context), suspended = {})
        return documents(publisherTo(targets::open, reread), cipher)
    }

    /** L'appli, dont aucune publication n'aboutit : [refusal] à chaque fois. */
    fun documentsRefused(refusal: () -> Exception): LegacyDocuments =
        documents(publisherTo({ _, _, _ -> throw refusal() }, reread = { error("rien n'est publié") }), RecentsCipher())

    private fun documents(publisher: OutputPublisher, cipher: RecentsCipher) = LegacyDocuments(
        folders = LegacyFolders({ listOf(outputs) }, File(root, "files/legacy")),
        publisher = publisher,
        recents = RecentDocuments(data, RecentsEntry(cipher), DocumentAccess(context), Dispatchers.IO, store.scope),
        data = data,
        io = Dispatchers.IO,
        scope = store.scope,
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
        store.close()
        root.deleteRecursively()
    }
}
