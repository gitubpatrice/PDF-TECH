package com.pdftech.pdf_tech.core

import android.text.format.Formatter
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * Un texte choisi loin de l'écran et écrit dans sa langue au moment de le montrer : tout passe par les ressources, rien
 * d'écrit dans le code n'échappe aux traductions (R-24). Repris de Read Files Tech (3f474a8, `ui/common/UiText.kt`).
 */
sealed interface UiText {
    /** La ressource [id], et ses arguments, qui peuvent eux-mêmes être des [UiText]. */
    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** La ressource au pluriel [id], pour [count], son premier argument. */
    data class Quantity(@param:PluralsRes val id: Int, val count: Int) : UiText

    /** Une taille en octets, dans l'unité et l'écriture de la langue. */
    data class Size(val bytes: Long) : UiText
}

fun uiText(@StringRes id: Int, vararg args: Any): UiText = UiText.Res(id, args.toList())

fun quantityText(@PluralsRes id: Int, count: Int): UiText = UiText.Quantity(id, count)

@Suppress("SpreadOperator") // `stringResource` ne prend ses arguments, un ou deux ici, que de cette façon.
@Composable
fun UiText.resolve(): String = when (this) {
    is UiText.Res -> stringResource(id, *args.map { if (it is UiText) it.resolve() else it }.toTypedArray())
    is UiText.Quantity -> pluralStringResource(id, count, count)
    is UiText.Size -> Formatter.formatShortFileSize(LocalContext.current, bytes)
}
