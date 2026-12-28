package com.pdftech.pdf_tech.architecture.faults

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.Size
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.newSingleThreadContext
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.logging.Logger
import kotlin.concurrent.thread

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
