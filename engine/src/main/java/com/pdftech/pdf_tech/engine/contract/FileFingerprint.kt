package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.security.MessageDigest

/**
 * L'empreinte d'un fichier : sa taille et son SHA-256. Celle de l'entrée qu'un plan a jugée se calcule pendant la copie
 * que `check` en fait dans l'espace de travail (D-057) : `run` n'exécute le plan que sur une copie qui a cette empreinte.
 * La porte de l'appli la compare à l'original avant de le remplacer, et relit de même ce qu'elle y a écrit (D-063, E5).
 * Ce n'est pas un terme du plan : l'utilisateur ne la voit pas.
 *
 * [sha256] est écrit en hexadécimal minuscule : une valeur, comparée par valeur, qui traverse le Binder telle quelle.
 */
@Parcelize
public data class FileFingerprint(val size: Long, val sha256: String) : Parcelable {
    init {
        require(size >= 0) { "taille négative" }
        require(SHA256.matches(sha256)) { "empreinte SHA-256 mal formée" }
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/** Calcule une [FileFingerprint] au fil d'une lecture ou d'une copie : [update] pour chaque morceau, puis [finish], une fois. */
public class FingerprintDigest {
    private val digest = MessageDigest.getInstance("SHA-256")

    /** Les octets reçus jusqu'ici. */
    public var size: Long = 0
        private set

    /** Les [count] premiers octets de [bytes], qui suivent les précédents. */
    public fun update(bytes: ByteArray, count: Int) {
        digest.update(bytes, 0, count)
        size += count
    }

    /** L'empreinte de tout ce que [update] a reçu. */
    public fun finish(): FileFingerprint = FileFingerprint(size, digest.digest().toHexString())
}
