package com.pdftech.pdf_tech.engine.document

/**
 * La `NullPointerException` qu'Android lève à la place d'un manque de mémoire dans `String.getBytes` en ISO-8859-1
 * ([meansOutOfMemory] ; D-061, E5), telle qu'observée sur l'API 26 et le S9 : sans message, levée par la native
 * `libcore.util.CharsetUtils.toIsoLatin1Bytes` qu'appelle `String.getBytes`. Sa forme seule, sans rien épuiser.
 */
// ThrowingExceptionsWithoutMessageOrCause : celle d'Android n'a ni message ni cause ; la copie doit lui ressembler.
@Suppress("ThrowingExceptionsWithoutMessageOrCause")
internal fun disguisedOutOfMemory(): NullPointerException = NullPointerException().apply {
    stackTrace = arrayOf(
        StackTraceElement("libcore.util.CharsetUtils", "toIsoLatin1Bytes", null, NATIVE_LINE),
        StackTraceElement("java.lang.String", "getBytes", "String.java", GET_BYTES_LINE),
    )
}

/** Le numéro de ligne d'une méthode native dans une pile (`StackTraceElement.isNativeMethod`). */
internal const val NATIVE_LINE = -2

/** La ligne de `String.getBytes` dans la pile vue sur le S9. */
private const val GET_BYTES_LINE = 948
