package com.pdftech.pdf_tech.engine.document

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Un ensemble qui compare par identité. Deux objets de PdfBox égaux (deux dictionnaires aux mêmes entrées) restent deux
 * objets du document, et un parcours qui les confondrait en sauterait un.
 */
internal fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())

/**
 * Un ensemble qui compare par identité, comme [identitySet], et rend ses éléments dans l'ordre où ils y sont entrés :
 * l'ordre d'un [identitySet] suit les adresses des objets, qui changent d'une exécution à l'autre.
 */
internal fun <T> orderedIdentitySet(): MutableSet<T> = OrderedIdentitySet()

private class OrderedIdentitySet<T> : AbstractMutableSet<T>() {
    private val entries = LinkedHashMap<Identity<T>, T>()

    override val size: Int get() = entries.size

    override fun add(element: T): Boolean = entries.putIfAbsent(Identity(element), element) == null

    override fun contains(element: T): Boolean = Identity(element) in entries

    override fun remove(element: T): Boolean = entries.remove(Identity(element)) != null

    override fun iterator(): MutableIterator<T> = entries.values.iterator()

    /** [value], égal à lui seul. */
    private class Identity<T>(val value: T) {
        override fun equals(other: Any?): Boolean = other is Identity<*> && other.value === value

        override fun hashCode(): Int = System.identityHashCode(value)
    }
}
