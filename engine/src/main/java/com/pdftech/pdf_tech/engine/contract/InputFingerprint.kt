package com.pdftech.pdf_tech.engine.contract

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * L'empreinte de l'entrée qu'un plan a jugée (D-057) : sa taille et son SHA-256, calculés pendant la copie que `check`
 * en fait dans l'espace de travail. `run` n'exécute le plan que sur une copie qui a cette empreinte ; la porte la
 * comparera à l'original avant de le remplacer (étape 3). Ce n'est pas un terme du plan : l'utilisateur ne la voit pas.
 *
 * [sha256] est écrit en hexadécimal minuscule : une valeur, comparée par valeur, qui traverse le Binder telle quelle.
 */
@Parcelize
internal data class InputFingerprint(val size: Long, val sha256: String) : Parcelable {
    init {
        require(size >= 0) { "taille négative" }
        require(SHA256.matches(sha256)) { "empreinte SHA-256 mal formée" }
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
