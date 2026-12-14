package com.pdftech.pdf_tech.engine.document

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** L'ensemble par identité qui garde l'ordre d'entrée ([orderedIdentitySet]). */
class IdentitySetTest {
    // Égales, mais deux objets : `String(CharArray)` en crée un neuf à chaque appel.
    private val first = String(charArrayOf('a'))
    private val twin = String(charArrayOf('a'))
    private val other = String(charArrayOf('b'))

    @Test
    fun `two equal objects are two elements`() {
        val set = orderedIdentitySet<String>()

        assertThat(set.add(first)).isTrue()
        assertThat(set.add(twin)).isTrue()
        assertThat(set.add(first)).isFalse()

        assertThat(set).hasSize(2)
        assertThat(set.contains(String(charArrayOf('a')))).isFalse()
    }

    @Test
    fun `gives its elements back in the order they came in`() {
        val set = orderedIdentitySet<String>()
        listOf(other, twin, first).forEach { set.add(it) }

        assertThat(set.map { System.identityHashCode(it) })
            .containsExactly(System.identityHashCode(other), System.identityHashCode(twin), System.identityHashCode(first))
            .inOrder()
    }

    @Test
    fun `removes an element by identity, and through its iterator`() {
        val set = orderedIdentitySet<String>()
        listOf(first, twin, other).forEach { set.add(it) }

        assertThat(set.remove(String(charArrayOf('b')))).isFalse()
        assertThat(set.remove(twin)).isTrue()
        set.iterator().apply { next() }.remove()

        assertThat(set.single()).isSameInstanceAs(other)
    }
}
