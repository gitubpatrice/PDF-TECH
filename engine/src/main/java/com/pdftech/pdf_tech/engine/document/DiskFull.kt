package com.pdftech.pdf_tech.engine.document

import android.system.ErrnoException
import android.system.OsConstants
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

/** [this] et ses causes, chacune une fois : une chaîne qui boucle ne fait pas tourner la lecture. */
internal fun Throwable.causes(): Sequence<Throwable> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    return generateSequence(this) { it.cause }.takeWhile(seen::add)
}
