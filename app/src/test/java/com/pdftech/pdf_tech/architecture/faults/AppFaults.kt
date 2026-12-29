package com.pdftech.pdf_tech.architecture.faults

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.pdftech.pdf_tech.engine.client.IEngineService
import com.pdftech.pdf_tech.engine.client.IInputSource
import com.pdftech.pdf_tech.engine.client.IJobListener
import com.pdftech.pdf_tech.engine.client.ISession
import com.pdftech.pdf_tech.engine.client.ISessionListener
import com.pdftech.pdf_tech.engine.client.ISessionTaskListener
import com.pdftech.pdf_tech.engine.contract.Plan
import java.io.File
import java.io.FileInputStream
import java.nio.file.Path

/** Chaque interface du fil (R-03), nommée une fois ; jamais exécuté, comme tout ce fichier. */
internal class R03 {
    fun jobs(service: IEngineService, input: IInputSource, listener: IJobListener) = listOf(service, input, listener)

    fun sessions(session: ISession, listener: ISessionListener, tasks: ISessionTaskListener) = listOf(session, listener, tasks)
}

/** Ce que R-05 interdit à un écran ; le reste, `MediaStore` et les descripteurs, est chez [R18]. */
internal class R05 {
    fun faults(context: Context, file: File, path: Path) = listOf(context.contentResolver, file.readText(), path)

    fun byName(context: Context) =
        listOf(context.openFileInput("faute"), context.openFileOutput("faute", Context.MODE_PRIVATE), FileInputStream("faute"))
}

internal class R12 {
    fun faults(plan: Plan<*>) = plan.accept(emptySet())
}

/** Ce qu'une autre porte ouvrirait dans le stockage (R-18) ; les écritures dans un fichier sont dans [FileWrites]. */
internal class R18 {
    fun faults(resolver: ContentResolver, provider: ContentProviderClient, uri: Uri) = listOf(
        MediaStore.Files.getContentUri("external"),
        MediaStore.getPickImagesMaxLimit(),
        resolver.openOutputStream(uri),
        resolver.openAssetFileDescriptor(uri, "w"),
        resolver.openFileDescriptor(uri, "w"),
        resolver.openFile(uri, "w", null),
        resolver.insert(uri, ContentValues()),
        resolver.update(uri, ContentValues(), null, null),
        resolver.delete(uri, null, null),
        provider.openFile(uri, "w"),
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        DocumentsContract.createDocument(resolver, uri, "application/pdf", "faute"),
        DocumentsContract.deleteDocument(resolver, uri),
        DocumentsContract.renameDocument(resolver, uri, "faute"),
        DocumentsContract.moveDocument(resolver, uri, uri, uri),
        DocumentsContract.copyDocument(resolver, uri, uri),
        DocumentsContract.removeDocument(resolver, uri, uri),
    )
}

/** Une permission durable prise ou rendue ailleurs que dans sa classe (R-27). */
internal class R27 {
    fun faults(resolver: ContentResolver, uri: Uri) = listOf(
        resolver.takePersistableUriPermission(uri, 1),
        resolver.releasePersistableUriPermission(uri, 1),
    )
}

/** Un fichier prêté sans passer par la borne de ce qui se prête (R-28). */
internal class R28 {
    fun faults(context: Context, file: File) = FileProvider.getUriForFile(context, "faute", file)
}
