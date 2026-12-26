package com.pdftech.pdf_tech.engine.service

import android.os.Process
import android.system.ErrnoException
import android.system.Os
import java.io.File

/** Les fichiers qu'un processus de l'appli tient ouverts, tels que les lit le noyau (`/proc/<pid>/fd`). */
internal object OpenFiles {
    private const val DELETED = " (deleted)"

    /**
     * Les chemins des descripteurs de [pid], fichiers effacés compris. Un descripteur fermé entre la liste et sa lecture n'y est
     * plus. Un processus dont la liste ne se lit pas est une erreur du test : elle passerait pour un processus propre.
     */
    fun of(pid: Int = Process.myPid()): List<String> =
        checkNotNull(File("/proc/$pid/fd").listFiles()) { "descripteurs de $pid illisibles" }.mapNotNull { descriptor ->
            try {
                Os.readlink(descriptor.path).removeSuffix(DELETED)
            } catch (expected: ErrnoException) {
                null
            }
        }

    /** Ceux de [pid] sous [roots], ou qui sont l'un d'eux. */
    fun under(vararg roots: File, pid: Int = Process.myPid()): List<String> {
        val prefixes = roots.map { it.canonicalPath }
        return of(pid).filter { path -> prefixes.any { path == it || path.startsWith("$it/") } }
    }
}
