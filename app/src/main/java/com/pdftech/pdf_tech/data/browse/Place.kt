package com.pdftech.pdf_tech.data.browse

import android.net.Uri
import android.os.Parcelable
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.pdftech.pdf_tech.data.files.DocumentInfo
import com.pdftech.pdf_tech.data.files.DocumentRef
import kotlinx.parcelize.Parcelize
import java.time.Instant

/** Un lieu où chercher un PDF (D-069, 1). */
sealed interface Place : Parcelable {
    /** Tous les PDF qu'Android nous montre, sans dossiers. */
    @Parcelize
    data object Phone : Place

    /** Le stockage du téléphone et ses cartes : là où commence l'explorateur. */
    @Parcelize
    data object Volumes : Place

    /** Un dossier que l'appli lit elle-même. */
    @Parcelize
    data class Disk(val path: String) : Place

    /** Un dossier confié par le sélecteur d'Android, ou un de ses sous-dossiers : son adresse, sous l'arbre confié. */
    @Parcelize
    data class Tree(val uri: String) : Place {
        constructor(uri: Uri) : this(uri.toString())

        val address: Uri get() = uri.toUri()

        companion object {
            /** Où le sélecteur d'Android commence : ailleurs, il montre souvent un dossier qu'il refuse. */
            val START: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")

            /** Le dossier que rend le sélecteur d'Android : il en donne l'arbre, pas l'adresse. */
            fun chosen(tree: Uri) = Tree(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)))
        }
    }
}

/** Ce que contient un lieu, ou ce qui empêche de le savoir. */
sealed interface Listing {
    data class Found(
        /** Nul si le lieu n'a pas de nom à lui, ou si son fournisseur n'en dit rien. */
        val name: String? = null,
        val folders: List<FoundFolder> = emptyList(),
        val documents: List<FoundDocument> = emptyList(),
        /** Android ne nous montre que les documents de PDF Tech. */
        val isOnlyOurs: Boolean = false,
        /** Son fournisseur cherche encore : le reste va venir (D-070, 4). */
        val isLoading: Boolean = false,
    ) : Listing

    /** Supprimé, déplacé, ou sur une carte retirée. */
    data object Gone : Listing

    /** Android ne nous le laisse plus. */
    data object Closed : Listing

    /** Une panne : ni vide, ni parti. */
    data object Failed : Listing

    /** Sous Android 8 et 9, rien ne se lit sans la permission de stockage. */
    data object PermissionNeeded : Listing
}

/** [name] est nul si son fournisseur n'en dit rien. */
data class FoundFolder(val place: Place, val name: String?)

data class FoundDocument(val ref: DocumentRef, val info: DocumentInfo, val modifiedAt: Instant?)
