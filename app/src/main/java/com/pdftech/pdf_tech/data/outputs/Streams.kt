package com.pdftech.pdf_tech.data.outputs

import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.contract.FileFingerprint
import com.pdftech.pdf_tech.engine.contract.FingerprintDigest
import java.io.File
import java.io.InputStream
import java.io.OutputStream

private const val CHUNK_BYTES = 64 * 1024

/** Lit ce flux jusqu'au bout, [seen] recevant chaque morceau ; [cancellation] se lit avant chacun. */
internal fun InputStream.forEachChunk(cancellation: CancellationSignal?, seen: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(CHUNK_BYTES)
    while (true) {
        cancellation?.throwIfCanceled()
        val count = read(buffer)
        if (count < 0) return
        seen(buffer, count)
    }
}

/** Copie ce fichier dans [target], morceau par morceau, [seen] recevant chacun. */
internal fun File.copyInto(
    target: OutputStream,
    cancellation: CancellationSignal?,
    seen: (ByteArray, Int) -> Unit = { _, _ -> },
) = inputStream().use { source ->
    source.forEachChunk(cancellation) { bytes, count ->
        target.write(bytes, 0, count)
        seen(bytes, count)
    }
}

/** Les noms de ce dossier tiennent alors à une coupure de courant ; un stockage qui ne le permet pas s'en passe. */
internal fun File.syncFolder() {
    try {
        val directory = Os.open(path, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(directory)
        } finally {
            Os.close(directory)
        }
    } catch (expected: ErrnoException) {
        // Au mieux.
    }
}

/** L'empreinte de ce fichier. */
internal fun File.fingerprint(cancellation: CancellationSignal? = null): FileFingerprint {
    val digest = FingerprintDigest()
    inputStream().use { it.forEachChunk(cancellation, digest::update) }
    return digest.finish()
}
