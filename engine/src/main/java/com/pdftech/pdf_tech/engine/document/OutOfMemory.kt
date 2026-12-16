package com.pdftech.pdf_tech.engine.document

/**
 * [this] dit que le tas est épuisé : un `OutOfMemoryError`, ou la `NullPointerException` qu'Android lève à sa place
 * dans `String.getBytes`, dans la chaîne de ses causes parcourue en entier ([causes]).
 *
 * `String.getBytes` en ISO-8859-1 et en US-ASCII appelle les natives `libcore.util.CharsetUtils.toIsoLatin1Bytes` et
 * `toAsciiBytes`, qui allouent le tableau d'octets par JNI : quand il ne s'alloue pas, elles lèvent une
 * `NullPointerException` sans message, et le manque de mémoire est perdu. Observé (D-061, E5) : sur l'API 26, par une
 * sonde sous `dalvikvm` (sur un tas épuisé, `getBytes` lève cette exception en ISO-8859-1 et en US-ASCII, et
 * `OutOfMemoryError` en UTF-8, comme un tableau alloué directement) ; sur le S9 (API 29), par le lest d'E3, dans
 * l'enregistrement : `COSWriter` de PdfBox écrit ainsi chaque objet. Ces natives ne la lèvent pas autrement :
 * `String.getBytes` leur passe la chaîne même, jamais nulle.
 */
internal fun Throwable.meansOutOfMemory(): Boolean = causes().any { cause ->
    cause is OutOfMemoryError || cause.isDisguisedOutOfMemory()
}

/** La forme du manque de mémoire que donnent les natives de `CharsetUtils` : levée par l'une d'elles, en haut de pile. */
private fun Throwable.isDisguisedOutOfMemory(): Boolean {
    val thrower = stackTrace.firstOrNull()
    return this is NullPointerException && thrower != null && thrower.isNativeMethod && thrower.className == CHARSET_UTILS
}

private const val CHARSET_UTILS = "libcore.util.CharsetUtils"
