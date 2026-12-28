package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** La carte des paquets, et la chasse aux lignes mortes, sur des classes décrites à la main. */
class ArchitectureTest {
    @Test
    fun `an edge the map does not allow is a breach`() {
        val map = PackageMap("app", mapOf("ui" to setOf("data"), "data" to emptySet()))
        val files = listOf(
            fileOf("app.ui.Screen", classes = setOf("app.data.Store", "app.ui.Other", "java.io.File", "application.Other")),
            fileOf("app.data.Store", classes = setOf("app.ui.Screen")),
        )
        assertThat(map.breaches(files)).containsExactly("R-04 : app.data.Store nomme app.ui.Screen")
    }

    /** `ui` permis ne permet pas `ui.home` : chaque paquet est une ligne de la carte. */
    @Test
    fun `a package holds only its own classes`() {
        val map = PackageMap("app", mapOf("" to setOf("ui"), "ui" to emptySet(), "ui.home" to emptySet()))
        assertThat(map.breaches(listOf(fileOf("app.Main", classes = setOf("app.ui.Theme", "app.ui.home.Home")))))
            .containsExactly("R-04 : app.Main nomme app.ui.home.Home")
    }

    @Test
    fun `a package missing from the map is a breach, with or without edges`() {
        val map = PackageMap("app", mapOf("ui" to emptySet()))
        assertThat(map.breaches(listOf(fileOf("app.fresh.A")))).containsExactly("R-04 : app.fresh.A, d'un paquet absent de la carte")
    }

    @Test
    fun `the resources are seen by those the map names`() {
        val map = PackageMap("app", mapOf("" to emptySet(), "ui" to setOf(PackageMap.R), "data" to setOf("")))
        val files = listOf("app.ui.A", "app.data.A", "app.Main").map { fileOf(it, classes = setOf("app.R\$string")) }
        assertThat(map.breaches(files)).containsExactly("R-04 : app.data.A nomme app.R\$string", "R-04 : app.Main nomme app.R\$string")
    }

    @Test
    fun `a cycle of the map is found, wherever it starts`() {
        assertThat(PackageMap("app", mapOf("a" to setOf("b", "c"), "b" to setOf("c"), "c" to emptySet())).cycle()).isNull()
        assertThat(PackageMap("app", mapOf("a" to setOf("b"), "b" to setOf("c"), "c" to setOf("b"))).cycle())
            .containsExactly("b", "c", "b").inOrder()
    }

    @Test
    fun `what guards nothing is reported, line by line`() {
        val rule = Rule(
            "R-1",
            inside = setOf("app.gone"),
            classes = listOf("java.io.File"),
            members = listOf("java.io.File.renameTo"),
            strings = listOf("DocMDP"),
            exceptions = mapOf("app.Old" to Exemption("partie", "java.io.File")),
        )
        val shown = fileOf("faults.R1", classes = setOf("java.io.File"))
        val map = PackageMap("app", mapOf("ui" to setOf("data"), "data" to setOf("ui")))
        val architecture = Architecture(listOf(fileOf("app.ui.A")), map, listOf(rule), listOf(shown))
        assertThat(architecture.deadLines()).containsExactly(
            "R-1 : aucune classe fautive ne montre java.io.File.renameTo",
            "R-1 : aucune classe fautive ne montre « DocMDP »",
            "R-1 : l'exception app.Old pour java.io.File n'exempte rien",
            "R-1 : app.gone n'a aucune classe",
            "R-04 : la carte nomme data, qui n'a aucune classe",
            "R-04 : la carte permet le cycle ui → data → ui",
        )
    }

    @Test
    fun `breaches of the map and of every rule come together`() {
        val rules = listOf("java.io.File", "android.util.Log").map { Rule("R-${it.length}", classes = listOf(it)) }
        val file = fileOf("app.ui.A", classes = setOf("java.io.File", "android.util.Log", "app.data.B"))
        val architecture = Architecture(listOf(file), PackageMap("app", mapOf("ui" to emptySet())), rules, emptyList())
        assertThat(architecture.breaches()).hasSize(3)
    }
}

/** Une classe [name] qui nomme cela, et rien d'autre. */
internal fun fileOf(
    name: String = "app.A",
    classes: Set<String> = emptySet(),
    members: Set<String> = emptySet(),
    strings: Set<String> = emptySet(),
) = ClassFile(name, source = null, classes, members, strings)
