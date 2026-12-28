package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Ce qu'une règle voit, et ce qu'elle laisse passer, sur des classes décrites à la main. */
class RuleTest {
    @Test
    fun `a banned class is seen with its nested ones, not with a longer name`() {
        val rule = Rule("R-0", classes = listOf("java.io.File"))
        assertThat(rule.namesIn(fileOf(classes = setOf("java.io.File")))).containsExactly("java.io.File")
        assertThat(rule.namesIn(fileOf(classes = setOf("java.io.File\$PathStatus")))).containsExactly("java.io.File")
        assertThat(rule.namesIn(fileOf(classes = setOf("java.io.FileDescriptor", "java.io.IOException")))).isEmpty()
    }

    @Test
    fun `a banned package is seen with those it holds`() {
        val rule = Rule("R-0", classes = listOf("android.graphics.pdf."))
        assertThat(rule.namesIn(fileOf(classes = setOf("android.graphics.pdf.PdfRenderer")))).hasSize(1)
        assertThat(rule.namesIn(fileOf(classes = setOf("android.graphics.pdf.models.PageMatch")))).hasSize(1)
        assertThat(rule.namesIn(fileOf(classes = setOf("android.graphics.Bitmap")))).isEmpty()
    }

    @Test
    fun `a banned member is seen on its owner only, or on any`() {
        val rule = Rule("R-0", members = listOf("java.io.File.renameTo", "*.getContentResolver"))
        assertThat(rule.namesIn(fileOf(members = setOf("java.io.File.renameTo")))).containsExactly("java.io.File.renameTo")
        assertThat(rule.namesIn(fileOf(members = setOf("autre.File.renameTo", "java.io.File.getName")))).isEmpty()
        assertThat(rule.namesIn(fileOf(members = setOf("android.app.Activity.getContentResolver"))))
            .containsExactly("*.getContentResolver")
        assertThat(rule.namesIn(fileOf(members = setOf("un.Type.forgetContentResolver")))).isEmpty()
    }

    /** Kotlin appelle la jumelle dès qu'un argument est omis : l'interdit manquerait la forme la plus courante. */
    @Test
    fun `a function called with its default values is the same function`() {
        val rule = Rule("R-0", members = listOf("kotlin.io.FilesKt.writeText"))
        assertThat(rule.namesIn(fileOf(members = setOf("kotlin.io.FilesKt.writeText\$default")))).hasSize(1)
    }

    @Test
    fun `a banned string is seen whole`() {
        val rule = Rule("R-0", strings = listOf("DocMDP"))
        assertThat(rule.namesIn(fileOf(strings = setOf("DocMDP")))).containsExactly("« DocMDP »")
        assertThat(rule.namesIn(fileOf(strings = setOf("le DocMDP d'un document")))).isEmpty()
    }

    @Test
    fun `a rule judges its packages, and theirs, but not a name that starts alike`() {
        val inside = Rule("R-0", inside = setOf("app.ui"))
        assertThat(listOf("app.ui.A", "app.ui.home.A", "app.uix.A", "app.A").filter(inside::judges))
            .containsExactly("app.ui.A", "app.ui.home.A")
        val outside = Rule("R-0", outside = setOf("app.ui"))
        assertThat(listOf("app.ui.A", "app.ui.home.A", "app.uix.A", "app.A").filter(outside::judges))
            .containsExactly("app.uix.A", "app.A")
    }

    @Test
    fun `an exception covers a class with its lambdas, and nothing else`() {
        val rule = Rule("R-0", classes = listOf("java.io.File"), exceptions = mapOf("app.Copy" to Exemption("la copie", "java.io.File")))
        val files = listOf("app.Copy", "app.Copy\$run\$1", "app.CopyOther").map(::readerOf)
        assertThat(rule.breaches(files)).containsExactly("R-0 : app.CopyOther nomme java.io.File")
        assertThat(rule.idleExceptions(files)).isEmpty()
    }

    @Test
    fun `an exception frees its own bans only`() {
        val exceptions = mapOf("app.Copy" to Exemption("la copie", "java.io.File"))
        val rule = Rule("R-0", classes = listOf("java.io.File", "java.nio.file."), exceptions = exceptions)
        val file = fileOf("app.Copy", classes = setOf("java.io.File", "java.nio.file.Path"))
        assertThat(rule.breaches(listOf(file))).containsExactly("R-0 : app.Copy nomme java.nio.file.")
    }

    @Test
    fun `a rule may judge a single class, with its nested ones`() {
        val rule = Rule("R-0", inside = setOf("app.Main"))
        assertThat(listOf("app.Main", "app.Main\$onCreate\$1", "app.MainOther", "app.A").filter(rule::judges))
            .containsExactly("app.Main", "app.Main\$onCreate\$1")
    }

    /** L'exception d'une classe partie, d'une classe qui a cessé, et d'une classe que la règle ne juge pas. */
    @Test
    fun `an exception that spares nothing is reported`() {
        val reads = Exemption("lit un fichier", "java.io.File")
        val rule = Rule(
            "R-0",
            outside = setOf("app.data"),
            classes = listOf("java.io.File"),
            exceptions = listOf("app.Gone", "app.Clean", "app.data.Free", "app.Used").associateWith { reads },
        )
        val files = listOf("app.data.Free", "app.Used").map(::readerOf) + fileOf("app.Clean")
        assertThat(rule.idleExceptions(files))
            .containsExactly("app.Gone pour java.io.File", "app.Clean pour java.io.File", "app.data.Free pour java.io.File")
    }

    @Test
    fun `a package without any class is reported`() {
        val rule = Rule("R-0", inside = setOf("app.ui", "app.gone"), outside = setOf("app.data"))
        assertThat(rule.unknownPlaces(listOf(fileOf("app.ui.home.A"), fileOf("app.database.A"))))
            .containsExactly("app.gone", "app.data")
    }

    private fun readerOf(name: String) = fileOf(name, classes = setOf("java.io.File"))

    private fun Rule.namesIn(file: ClassFile) = bansNamedBy(file)
}
