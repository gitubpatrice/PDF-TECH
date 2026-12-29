package com.pdftech.pdf_tech.ui.navigation

import android.net.Uri
import android.os.Bundle
import androidx.core.os.BundleCompat
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT

/** L'argument de tous les écrans d'un document ; un outil lancé du catalogue n'en a pas. */
internal val documentArgument = navArgument(DOCUMENT_ARGUMENT) {
    type = DocumentRefType
    nullable = true
    defaultValue = null
}

/** Le motif de la route [route], qui peut porter un document. */
internal fun takingDocument(route: String) = "$route?$DOCUMENT_ARGUMENT={$DOCUMENT_ARGUMENT}"

/** [route], pour [document]. */
internal fun routeTo(route: String, document: DocumentRef) =
    "$route?$DOCUMENT_ARGUMENT=${DocumentRefType.serializeAsValue(document)}"

/**
 * Un document comme argument d'une route (D-067, 5) : il arrive de lui-même dans l'état sauvegardé du ViewModel. La navigation
 * n'écrit ses routes qu'en texte : son genre, puis son adresse ou son chemin.
 */
internal object DocumentRefType : NavType<DocumentRef?>(isNullableAllowed = true) {
    private const val PROVIDER = "provider:"
    private const val LOCAL = "local:"

    override fun put(bundle: Bundle, key: String, value: DocumentRef?) = bundle.putParcelable(key, value)

    override fun get(bundle: Bundle, key: String): DocumentRef? = BundleCompat.getParcelable(bundle, key, DocumentRef::class.java)

    /** [value], déjà rendu à lui-même par la navigation. */
    override fun parseValue(value: String): DocumentRef = if (value.startsWith(LOCAL)) {
        DocumentRef.Local(value.removePrefix(LOCAL))
    } else {
        DocumentRef.Provider(value.removePrefix(PROVIDER))
    }

    /** Codé : une adresse porte des barres, des « ? » et des « % » à elle. */
    override fun serializeAsValue(value: DocumentRef?): String = Uri.encode(
        when (value) {
            is DocumentRef.Provider -> PROVIDER + value.uri
            is DocumentRef.Local -> LOCAL + value.path
            null -> error("un document absent ne s'écrit pas dans une route")
        },
    )
}
