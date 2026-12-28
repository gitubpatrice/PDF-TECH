package com.pdftech.pdf_tech.architecture

/** Les règles qui valent pour les deux modules, chacun avec ses paquets. */
object CommonRules {
    /**
     * R-06 : les dispatchers et les fils s'injectent ; seuls [outside] en choisissent. Une portée faite à la main tourne sur
     * `Dispatchers.Default` sans le nommer : elle s'injecte aussi.
     */
    fun threads(outside: Set<String>, exceptions: Map<String, Exemption> = emptyMap()) = Rule(
        id = "R-06",
        outside = outside,
        classes = listOf(
            "android.os.HandlerThread",
            "java.util.Timer",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.Executors",
            "java.util.concurrent.ThreadPoolExecutor",
            "kotlin.concurrent.ThreadsKt",
            "kotlinx.coroutines.GlobalScope",
            "kotlinx.coroutines.ThreadPoolDispatcherKt",
        ),
        members = listOf(
            "java.lang.Thread.<init>",
            NEW_SCOPE,
            "kotlinx.coroutines.CoroutineScopeKt.MainScope",
            "kotlinx.coroutines.Dispatchers.getDefault",
            "kotlinx.coroutines.Dispatchers.getIO",
        ),
        exceptions = exceptions,
    )

    /** R-25 : aucun journal hors de [exceptions] ; R8 les retire de la release, dont le dex est relu en CI. */
    fun logs(exceptions: Map<String, Exemption> = emptyMap()) = Rule(
        id = "R-25",
        classes = listOf(LOG, "java.util.logging."),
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
            "android.media.ThumbnailUtils",
            "com.tom_roush.",
            "org.bouncycastle.",
        ),
        members = listOf(
            "*.loadThumbnail",
            "android.graphics.drawable.BitmapDrawable.<init>",
            "android.graphics.drawable.Drawable.createFromPath",
            "android.graphics.drawable.Drawable.createFromStream",
            "android.graphics.drawable.Icon.createWithContentUri",
            "android.graphics.drawable.Icon.createWithFilePath",
            "android.provider.DocumentsContract.getDocumentThumbnail",
        ),
    )

    /** Ce qui ouvre un fichier en écriture ou en change le nom : R-17 pour le moteur, R-18 pour l'appli. */
    val fileWriters = listOf(
        "java.io.FileOutputStream.<init>",
        "java.io.FileWriter.<init>",
        "java.io.PrintStream.<init>",
        "java.io.PrintWriter.<init>",
        RANDOM_ACCESS,
        "java.nio.channels.FileChannel.open",
        "java.nio.file.Files.copy",
        "java.nio.file.Files.createFile",
        "java.nio.file.Files.createTempFile",
        "java.nio.file.Files.move",
        "java.nio.file.Files.newBufferedWriter",
        "java.nio.file.Files.newOutputStream",
        "java.nio.file.Files.write",
        "java.io.File.createNewFile",
        "java.io.File.createTempFile",
        RENAME,
        "kotlin.io.FilesKt.writeBytes",
        "kotlin.io.FilesKt.writeText",
        "kotlin.io.FilesKt.appendBytes",
        "kotlin.io.FilesKt.appendText",
        "kotlin.io.FilesKt.copyTo",
        "kotlin.io.FilesKt.copyRecursively",
        "kotlin.io.path.PathsKt.appendText",
        "kotlin.io.path.PathsKt.writeText",
        DESCRIPTOR,
        "android.system.Os.open",
        "android.system.Os.rename",
        "android.util.AtomicFile.<init>",
        "*.openFileOutput",
    )

    // Ceux qu'une exception nomme aussi.
    const val NEW_SCOPE = "kotlinx.coroutines.CoroutineScopeKt.CoroutineScope"
    const val LOG = "android.util.Log"
    const val RANDOM_ACCESS = "java.io.RandomAccessFile.<init>"
    const val RENAME = "java.io.File.renameTo"
    const val DESCRIPTOR = "android.os.ParcelFileDescriptor.open"
}
