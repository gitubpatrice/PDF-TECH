package com.pdftech.pdf_tech.engine.document

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * [this] dit que le disque est plein : une `ErrnoException` `ENOSPC` ou `EDQUOT`, ou une [DiskFullException], dans la
 * chaîne de ses causes parcourue en entier. Les écritures du moteur passent par `FileOutputStream` et
 * `RandomAccessFile`, dont l'`IOException` porte en cause l'`ErrnoException` de l'appel système (`IoBridge`) ;
 * PdfBox, qui enveloppe parfois une erreur, garde sa cause.
 */
internal fun Throwable.meansDiskFull(): Boolean = causes().any { cause ->
    cause is DiskFullException ||
        (cause is ErrnoException && (cause.errno == OsConstants.ENOSPC || cause.errno == OsConstants.EDQUOT))
}

/**
 * Le filet du classement : le disque de [directory] n'a presque plus de place libre (`statvfs`, la place qu'une appli
 * peut encore prendre). Il ne vaut que mesuré avant que l'échec ne libère ce qu'il avait écrit, et il prend pour un
 * disque plein ce qui échoue sur un disque presque plein : un échec qui se relance, plutôt qu'un fichier sain refusé.
 * Faux si le disque ne se lit pas.
 */
internal fun diskNearlyFull(directory: File): Boolean = try {
    val status = Os.statvfs(directory.path)
    status.f_bavail * status.f_frsize < NEARLY_FULL_BYTES
} catch (expected: ErrnoException) {
    false
}

/** [this] et ses causes, chacune une fois : une chaîne qui boucle ne fait pas tourner la lecture. */
private fun Throwable.causes(): Sequence<Throwable> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    return generateSequence(this) { it.cause }.takeWhile(seen::add)
}

/**
 * Moins d'un mébioctet libre : le moteur écrit par morceaux de 64 Kio au plus, et PdfBox par pages de 4 Kio ; un échec
 * sous ce seuil a toutes les chances d'être le disque plein.
 */
private const val NEARLY_FULL_BYTES = 1L shl 20
