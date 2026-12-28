package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import android.os.Environment
import com.pdftech.pdf_tech.data.outputs.copyInto
import com.pdftech.pdf_tech.data.outputs.syncFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant

/**
 * Les copies que la 1.x faisait des documents choisis ou reçus : dans [cache], qu'Android vide quand il veut. Ici, elles
 * passent dans [home], sous le même chemin (D-065, B5 et B6) : l'arrivée se déduit du départ, un essai coupé se reprend, et
 * deux copies de même nom restent deux fichiers. Rien n'est jamais remplacé.
 */
internal class LegacyCopies(private val cache: File, private val home: File, private val sharedStorage: File) {
    constructor(context: Context) : this(
        cache = context.cacheDir,
        home = homeIn(context),
        sharedStorage = Environment.getExternalStorageDirectory(),
    )

    /**
     * Met à l'abri celles que l'utilisateur a peut-être modifiées : la 1.x y enregistrait annotations et formulaires, et c'est
     * parfois leur seul exemplaire.
     *
     * @throws IOException l'une d'elles n'a pas pu l'être.
     */
    fun shelterModified() {
        FOLDERS.map { File(cache, it) }.filter(File::exists)
            .flatMap { folder -> folder.walkTopDown().onFail { _, failure -> throw failure }.filter(File::isFile).toList() }
            // Un `.tmp` est un enregistrement que la 1.x n'a pas fini : le document d'avant est à côté.
            .filter { !it.isUnfinished && isPerhapsModified(it) }
            .forEach(::shelter)
    }

    /**
     * Où est maintenant le fichier que la 1.x nommait [path] : une copie, mise à l'abri si elle ne l'est pas encore ; le
     * stockage partagé, qu'elle appelait `/sdcard`, par son chemin réel. Un fichier disparu garde son chemin.
     *
     * @throws IOException la copie est là et n'a pas pu être mise à l'abri.
     */
    fun locate(path: String): String {
        val file = File(path).normalize()
        return when {
            path.startsWith(SDCARD) -> File(sharedStorage, path.removePrefix(SDCARD)).path
            FOLDERS.any { file.startsWith(File(cache, it)) } -> shelter(file).takeIf(File::exists)?.path ?: path
            else -> path
        }
    }

    /**
     * Efface celles qui restent au cache : intactes, leur original est chez l'utilisateur. Les autres passent d'abord à l'abri :
     * l'effacement ne se fie pas à ce qui a été fait un autre jour (D-065, D1).
     */
    fun clear() {
        shelterModified()
        settle()
        FOLDERS.forEach { File(cache, it).eraseOrThrow() }
    }

    /** Fait tenir à une coupure de courant tout ce qui vient d'être mis à l'abri : après quoi, on peut le noter. */
    fun settle() {
        if (!home.exists()) return
        home.walkTopDown().filter(File::isDirectory).forEach(File::syncFolder)
        home.parentFile?.syncFolder()
    }

    /**
     * Vrai sauf si [copy] est telle que la 1.x l'a faite : son dossier d'abord, puis elle, écrite dans la foulée. Un
     * enregistrement date le dossier après elle (la 1.x renomme, depuis la 1.12.0), ou la date, elle, bien plus tard (avant,
     * elle écrivait sur place). Dans le doute, dates égales comprises, elle l'est : en garder une pour rien ne perd rien.
     */
    private fun isPerhapsModified(copy: File): Boolean {
        val writing = Duration.between(dateOf(checkNotNull(copy.parentFile)), dateOf(copy))
        return writing <= Duration.ZERO || writing > LONGEST_COPY
    }

    /** Par `java.nio` : `File.lastModified` ne la donne qu'à la seconde sous Android 8. */
    private fun dateOf(file: File): Instant = Files.getLastModifiedTime(file.toPath()).toInstant()

    /** Là où est [copy] une fois à l'abri ; rien n'y est si elle n'existe nulle part. */
    private fun shelter(copy: File): File {
        val target = File(home, copy.relativeTo(cache).path)
        if (!target.exists() && copy.isFile) move(copy, target)
        return target
    }

    private fun move(copy: File, target: File) {
        val folder = checkNotNull(target.parentFile)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("dossier impossible à créer")
        try {
            Files.move(copy.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (expected: AtomicMoveNotSupportedException) {
            // Un cache compté à part peut refuser le renommage : copiée à côté, puis nommée entière.
            val whole = File(folder, "copie.tmp")
            FileOutputStream(whole).use { written ->
                copy.copyInto(written, cancellation = null)
                written.fd.sync()
            }
            Files.move(whole.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            copy.delete()
        }
    }

    companion object {
        /** Les documents choisis, et ceux reçus d'une autre appli. */
        private val FOLDERS = listOf("file_picker", "incoming")

        private const val SDCARD = "/sdcard/"

        /** Personne n'a choisi un document, ne l'a annoté et enregistré en si peu de temps. */
        private val LONGEST_COPY: Duration = Duration.ofSeconds(3)

        /** Où elles sont une fois à l'abri. */
        fun homeIn(context: Context): File = File(context.filesDir, "legacy")
    }
}

/** Un enregistrement que la 1.x n'a pas fini : elle écrivait à côté, sous `<nom>.tmp`, puis renommait. */
internal val File.isUnfinished: Boolean get() = extension == "tmp"

/** Efface ce fichier ou ce dossier, s'il existe. */
internal fun File.eraseOrThrow() {
    if (!deleteRecursively()) throw IOException("fichier qui reste")
}
