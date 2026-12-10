package com.pdftech.pdf_tech.engine.document

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Un ensemble qui compare par identité. Deux objets de PdfBox égaux (deux dictionnaires aux mêmes entrées) restent deux
 * objets du document, et un parcours qui les confondrait en sauterait un.
 */
internal fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
