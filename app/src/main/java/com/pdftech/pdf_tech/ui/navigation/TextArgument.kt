package com.pdftech.pdf_tech.ui.navigation

import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import androidx.core.os.BundleCompat
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavType
import androidx.navigation.navArgument

/**
 * Un objet comme argument d'une route (D-067, 5) : sous le nom [key], il arrive de lui-même dans l'état sauvegardé du ViewModel.
 * La navigation n'écrit ses routes qu'en texte : [write] rend le sien, son genre d'abord, et [read] le relit.
 */
internal class TextArgument<T : Parcelable>(
    private val key: String,
    private val kind: Class<T>,
    private val write: (T) -> String,
    private val read: (String) -> T,
) : NavType<T?>(isNullableAllowed = true) {
    /** Pour la destination qui le reçoit, et qui peut s'en passer. */
    val declared: NamedNavArgument
        get() = navArgument(key) {
            type = this@TextArgument
            nullable = true
            defaultValue = null
        }

    /** Le motif de la route [route], qui peut le porter. */
    fun patternOf(route: String) = "$route?$key={$key}"

    /** [route], pour [value]. */
    fun routeTo(route: String, value: T): String = "$route?$key=${serializeAsValue(value)}"

    override fun put(bundle: Bundle, key: String, value: T?) = bundle.putParcelable(key, value)

    override fun get(bundle: Bundle, key: String): T? = BundleCompat.getParcelable(bundle, key, kind)

    /** [value], déjà rendu à lui-même par la navigation. */
    override fun parseValue(value: String): T = read(value)

    /** Codé : une adresse porte des barres, des « ? » et des « % » à elle. */
    override fun serializeAsValue(value: T?): String =
        Uri.encode(write(requireNotNull(value) { "un argument absent ne s'écrit pas dans une route" }))
}
