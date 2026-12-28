package com.pdftech.pdf_tech.architecture.faults

import android.content.ContentResolver
import android.content.Context
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Point
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.pdf.PdfRenderer
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.util.AtomicFile
import android.util.Log
import android.util.Size
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.newSingleThreadContext
import org.bouncycastle.cms.CMSException
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.PrintStream
import java.io.PrintWriter
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Timer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.appendText
import kotlin.io.path.writeText

/** Chaque interdit de R-01, nommé une fois ; jamais exécuté, comme tout ce fichier. */
internal class R01 {
    fun faults(renderer: PdfRenderer, document: PDDocument, decoder: BitmapRegionDecoder, resolver: ContentResolver) = listOf(
        renderer,
        document,
        decoder,
        BitmapFactory.decodeByteArray(ByteArray(0), 0, 0),
        ImageDecoder.createSource(File("image")),
        resolver.loadThumbnail(Uri.EMPTY, Size(1, 1), null),
        Drawable.createFromPath("image"),
        Drawable.createFromStream(InputStream.nullInputStream(), null),
    )

    fun thumbnails(resolver: ContentResolver, resources: Resources, refused: CMSException) = listOf(
        ThumbnailUtils.createImageThumbnail(File("image"), Size(1, 1), null),
        BitmapDrawable(resources, InputStream.nullInputStream()),
        Icon.createWithContentUri(Uri.EMPTY),
        Icon.createWithFilePath("image"),
        DocumentsContract.getDocumentThumbnail(resolver, Uri.EMPTY, Point(), null),
        refused,
    )
}

/** Chaque interdit de R-06, nommé une fois. */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
internal class R06 {
    fun faults() = listOf(
        Dispatchers.IO,
        Dispatchers.Default,
        GlobalScope,
        newSingleThreadContext("fil"),
        Executors.newCachedThreadPool(),
        HandlerThread("fil"),
        Thread { },
        thread { },
        Timer(),
        CompletableFuture.supplyAsync { },
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()),
        CoroutineScope(EmptyCoroutineContext),
        MainScope(),
    )
}

/** Chaque écriture dans un fichier que R-17 et R-18 interdisent, nommée une fois. */
internal class FileWrites {
    fun faults(file: File) {
        FileOutputStream(file)
        FileWriter(file)
        RandomAccessFile(file, "rw")
        FileChannel.open(file.toPath())
        Files.newOutputStream(file.toPath())
        Files.write(file.toPath(), ByteArray(0))
        File.createTempFile("faute", null)
        file.renameTo(file)
        file.writeBytes(ByteArray(0))
        file.writeText("")
        file.appendBytes(ByteArray(0))
        file.appendText("")
        file.copyTo(file)
        file.copyRecursively(file)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        file.createNewFile()
        PrintStream(file)
        PrintWriter(file)
    }

    fun system(file: File, context: Context) {
        Os.open(file.path, 0, 0)
        Os.rename(file.path, file.path)
        AtomicFile(file)
        context.openFileOutput("faute", Context.MODE_PRIVATE)
    }

    fun paths(path: Path) {
        Files.copy(path, path)
        Files.createFile(path)
        Files.createTempFile("faute", null)
        Files.move(path, path)
        Files.newBufferedWriter(path)
        path.appendText("")
        path.writeText("")
    }
}

/** Chaque interdit de R-25, nommé une fois. */
@Suppress("PrintStackTrace")
internal class R25 {
    fun faults(error: Exception) {
        Log.d("faute", "journal d'Android")
        Logger.getLogger("faute")
        println("faute")
        System.out.flush()
        System.err.flush()
        error.printStackTrace()
        Thread.dumpStack()
    }
}
