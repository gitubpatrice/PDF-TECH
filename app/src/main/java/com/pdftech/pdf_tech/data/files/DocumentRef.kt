package com.pdftech.pdf_tech.data.files

/** Un document que l'appli sait retrouver d'une vie à l'autre (D-065, A4). */
sealed interface DocumentRef {
    /** Chez un fournisseur : l'URI qu'a rendue le sélecteur, ou MediaStore. */
    data class Provider(val uri: String) : DocumentRef

    /** Un fichier que l'appli ouvre elle-même, par son chemin réel : un même fichier n'en a qu'un. */
    data class Local(val path: String) : DocumentRef
}
