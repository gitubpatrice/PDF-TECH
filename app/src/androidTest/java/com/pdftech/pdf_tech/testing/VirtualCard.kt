package com.pdftech.pdf_tech.testing

import android.os.Build
import android.os.Environment
import com.google.common.truth.TruthJUnit.assume
import java.io.File

private const val MOUNTED_MILLIS = 30_000L
private const val LOOK_MILLIS = 200L

/** Deux secondes sans changement : le stockage ne repartira plus. */
private const val STEADY_LOOKS = 10

/** Un petit fichier que tout le monde lit, sous chaque Android. */
private const val READABLE_BY_ALL = "/system/etc/hosts"

/**
 * Une carte SD prêtée par Android : un disque virtuel, formaté en volume public comme une vraie carte. Sur émulateur seulement :
 * le téléphone de quelqu'un garderait un disque de plus si le test mourait.
 */
class VirtualCard {
    lateinit var directory: File
        private set

    fun insert() {
        assume().that(Build.HARDWARE).isEqualTo("ranchu")
        plug(isIn = true)
        shell("sm partition ${disks().first()} public")
        // « public:7,1 mounted 1234-ABCD » : le dernier mot est le nom de son dossier.
        val volume = awaited("aucun volume monté") { volumes("public").firstOrNull(::isMounted) }
        directory = File("/storage", volume.last())
    }

    /** Un fichier [name], posé par le shell : avant Android 11, l'appli n'écrit pas sur une carte. */
    fun put(name: String): File {
        val file = File(directory, name)
        shell("cp $READABLE_BY_ALL ${file.path}")
        return awaited("$file n'est pas là") { file.takeIf { it.length() > 0 } }
    }

    fun remove() = plug(isIn = false)

    /**
     * Android remonte alors TOUT le stockage, celui du téléphone compris : le test suivant le trouverait fermé, ou mourrait avec
     * lui. Ne rend la main qu'une fois qu'il est revenu, et qu'il tient.
     */
    private fun plug(isIn: Boolean) {
        shell("sm set-virtual-disk $isIn")
        var steady = 0
        awaited("le stockage n'est pas revenu") {
            val isBack = disks().isNotEmpty() == isIn && volumes("emulated").any(::isMounted) &&
                Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
            steady = if (isBack) steady + 1 else 0
            steady.takeIf { it == STEADY_LOOKS }
        }
    }

    private fun disks(): List<String> = listed("disks").filter { it.startsWith("disk:") }

    private fun volumes(kind: String): List<List<String>> = listed("volumes $kind").map { it.split(' ') }

    private fun listed(what: String): List<String> = shell("sm list-$what").lines().map(String::trim)

    private fun isMounted(volume: List<String>): Boolean = volume.getOrNull(1) == "mounted"

    private fun <T : Any> awaited(missing: String, look: () -> T?): T {
        val end = System.nanoTime() + MOUNTED_MILLIS * 1_000_000
        while (System.nanoTime() < end) {
            look()?.let { return it }
            Thread.sleep(LOOK_MILLIS)
        }
        error(missing)
    }
}
