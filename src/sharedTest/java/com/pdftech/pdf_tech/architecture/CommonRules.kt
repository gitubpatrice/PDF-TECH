package com.pdftech.pdf_tech.architecture

/** Les règles qui valent pour les deux modules, chacun avec ses paquets. */
object CommonRules {
    /** R-06 : les dispatchers et les fils s'injectent ; seuls [outside] en choisissent. */
    fun threads(outside: Set<String>) = Rule(
        id = "R-06",
        outside = outside,
        classes = listOf(
            "android.os.HandlerThread",
            "java.util.concurrent.Executors",
            "kotlin.concurrent.ThreadsKt",
            "kotlinx.coroutines.GlobalScope",
            "kotlinx.coroutines.ThreadPoolDispatcherKt",
        ),
        members = listOf(
            "java.lang.Thread.<init>",
            "kotlinx.coroutines.Dispatchers.getDefault",
            "kotlinx.coroutines.Dispatchers.getIO",
        ),
    )

    /** R-25 : aucun journal hors de [exceptions] ; R8 les retire de la release, dont le dex est relu en CI. */
    fun logs(exceptions: Map<String, String> = emptyMap()) = Rule(
        id = "R-25",
        classes = listOf("android.util.Log", "java.util.logging."),
        members = listOf(
            "*.printStackTrace",
            "java.lang.System.err",
            "java.lang.System.out",
            "java.lang.Thread.dumpStack",
        ),
        exceptions = exceptions,
    )

    /** R-01 : ce qui lit le contenu d'un fichier de l'utilisateur ne tourne que dans `:pdf`, donc nulle part dans [inside]. */
    fun readers(inside: Set<String> = emptySet()) = Rule(
        id = "R-01",
        inside = inside,
        classes = listOf(
            "android.graphics.BitmapFactory",
            "android.graphics.BitmapRegionDecoder",
            "android.graphics.ImageDecoder",
            "android.graphics.pdf.",
            "com.tom_roush.",
        ),
        members = listOf(
            "*.loadThumbnail",
            "android.graphics.drawable.Drawable.createFromPath",
            "android.graphics.drawable.Drawable.createFromStream",
        ),
    )

    /** Ce qui ouvre un fichier en écriture ou en change le nom : R-17 pour le moteur, R-18 pour l'appli. */
    val fileWriters = listOf(
        "java.io.FileOutputStream.<init>",
        "java.io.FileWriter.<init>",
        "java.io.RandomAccessFile.<init>",
        "java.nio.channels.FileChannel.open",
        "java.nio.file.Files.newOutputStream",
        "java.nio.file.Files.write",
        "java.io.File.createTempFile",
        "java.io.File.renameTo",
        "kotlin.io.FilesKt.writeBytes",
        "kotlin.io.FilesKt.writeText",
        "kotlin.io.FilesKt.appendBytes",
        "kotlin.io.FilesKt.appendText",
        "kotlin.io.FilesKt.copyTo",
        "kotlin.io.FilesKt.copyRecursively",
        "android.os.ParcelFileDescriptor.open",
    )
}
