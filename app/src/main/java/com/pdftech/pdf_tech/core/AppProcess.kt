package com.pdftech.pdf_tech.core

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException

/**
 * Le processus de l'appli qui tourne (R-02) : le principal, ou un ouvrier (`:pdf`), où aucun graphe d'injection ne naît
 * et où rien ne se purge. Repris de Read Files Tech (3f474a8, `startup/AppProcess.kt`), avec une seconde source pour le
 * nom : un principal pris pour un ouvrier n'aurait ni graphe ni barrière ouverte, et l'appli ne ferait rien (D-063, B4 bis).
 */
enum class AppProcess {
    Main,
    Worker,

    /** Son nom ne se lit d'aucune façon. Le principal, à coup presque sûr : il démarre, mais ne purge ni n'arrête rien. */
    Unknown,
    ;

    companion object {
        /** Le processus nommé [name] dans l'appli [packageName] : le principal porte son nom, un ouvrier y ajoute `:suffixe`. */
        fun named(name: String?, packageName: String): AppProcess = when (name) {
            null -> Unknown
            packageName -> Main
            else -> Worker
        }

        fun current(context: Context): AppProcess =
            named(systemName() ?: nameAmongRunning(context), context.packageName)

        /** Le nom que donne le système depuis Android 9, `/proc/self/cmdline` avant. */
        private fun systemName(): String? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName() else commandLineName()

        private fun commandLineName(): String? = try {
            File("/proc/self/cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().decodeToString().ifEmpty { null }
        } catch (expected: IOException) {
            null
        }

        private fun nameAmongRunning(context: Context): String? =
            context.getSystemService(ActivityManager::class.java)
                .runningAppProcesses
                ?.firstOrNull { it.pid == Process.myPid() }
                ?.processName
    }
}
