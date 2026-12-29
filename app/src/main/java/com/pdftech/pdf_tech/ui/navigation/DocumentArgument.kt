package com.pdftech.pdf_tech.ui.navigation

import com.pdftech.pdf_tech.data.files.DocumentRef
import com.pdftech.pdf_tech.ui.common.DOCUMENT_ARGUMENT

private const val PROVIDER = "provider:"
private const val LOCAL = "local:"

/** Le document d'un écran (D-067, 5) ; un outil lancé du catalogue n'en a pas. */
internal val documentArgument = TextArgument(
    key = DOCUMENT_ARGUMENT,
    kind = DocumentRef::class.java,
    write = { ref ->
        when (ref) {
            is DocumentRef.Provider -> PROVIDER + ref.uri
            is DocumentRef.Local -> LOCAL + ref.path
        }
    },
    read = { text ->
        if (text.startsWith(LOCAL)) DocumentRef.Local(text.removePrefix(LOCAL)) else DocumentRef.Provider(text.removePrefix(PROVIDER))
    },
)
