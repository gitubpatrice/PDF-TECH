package com.pdftech.pdf_tech.data.files

import android.net.Uri
import android.os.Parcelable
import androidx.core.net.toUri
import kotlinx.parcelize.Parcelize

/**
 * Un document que l'appli sait retrouver d'une vie à l'autre (D-065, A4), et la seule façon d'en désigner un (D-066, A).
 * Un écran le garde dans son état sauvegardé.
 */
sealed interface DocumentRef : Parcelable {
    /** Chez un fournisseur : l'URI qu'a rendue le sélecteur, ou MediaStore ; et tout ce que désigne une autre appli. */
    @Parcelize
    data class Provider(val uri: String) : DocumentRef {
        constructor(uri: Uri) : this(uri.toString())

        val address: Uri get() = uri.toUri()
    }

    /**
     * Un fichier que l'appli ouvre elle-même, par son chemin réel : un même fichier n'en a qu'un. Ne naît que de nos listes,
     * jamais de ce qu'une autre appli envoie : elle nous ferait lire nos fichiers privés.
     */
    @Parcelize
    data class Local(val path: String) : DocumentRef
}
