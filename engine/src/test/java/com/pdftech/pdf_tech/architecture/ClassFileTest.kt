package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory

/** Le lecteur de classes, sur une vraie classe : ce que `kotlinc` écrit, et non l'idée qu'on s'en fait. */
class ClassFileTest {
    private val compiled = ClassFile.compiledWith(Sample::class.java)
    private val sample = compiled.single { it.name == Sample::class.java.name }

    @Test
    fun `a class says its name, its source and its first level`() {
        assertThat(sample.name).endsWith(".architecture.Sample")
        assertThat(sample.source).isEqualTo("ClassFileTest.kt")
        assertThat(sample.isFromJava).isFalse()
        assertThat(sample.classes).doesNotContain(sample.name)
        val nested = compiled.single { it.name == Sample.Inner::class.java.name }
        assertThat(nested.name).endsWith("Sample\$Inner")
        assertThat(nested.outer).isEqualTo(sample.name)
    }

    /** Un type de paramètre, jamais appelé, et l'argument d'un type générique, que seule la signature garde. */
    @Test
    fun `a type only declared is named`() {
        assertThat(sample.classes).containsAtLeast(
            "java.util.zip.ZipFile",
            "java.util.Locale",
            "java.lang.Thread\$State",
            "kotlin.jvm.functions.Function0",
        )
    }

    @Test
    fun `calls, constructors and fields are members`() {
        assertThat(sample.members).containsAtLeast("java.io.File.<init>", "java.io.File.getName", "java.lang.System.out")
        // Hérité, il porte le nom de la classe qui l'appelle.
        assertThat(sample.members).contains("${sample.name}.getInherited")
    }

    /** Une propriété et une référence de fonction : le source ne montre ni parenthèse ni point. */
    @Test
    fun `a reference to a function is seen, in the class or in the one written for it`() {
        val named = compiled.filter { it.outer == sample.name }.flatMap { it.members }
        assertThat(named).contains("java.io.File.canRead")
    }

    /** `Long` et `Double` prennent deux places dans la table : mal comptées, tout ce qui suit serait lu de travers. */
    @Test
    fun `constants after a wide one are read`() {
        assertThat(sample.strings).containsAtLeast("avant", "après", "accentuée : é, et 𝄞 hors du plan de base")
    }

    @Test
    fun `an archive reads like a folder`() {
        val folder = createTempDirectory().toFile()
        try {
            val archive = File(folder, "classes.jar")
            val path = "${Sample::class.java.name.replace('.', '/')}.class"
            JarOutputStream(archive.outputStream()).use { jar ->
                jar.putNextEntry(JarEntry("lisez-moi.txt"))
                jar.putNextEntry(JarEntry(path))
                Sample::class.java.classLoader!!.getResourceAsStream(path)!!.use { it.copyTo(jar) }
            }
            val read = ClassFile.inArchive(archive).single()
            assertThat(read.name).isEqualTo(sample.name)
            assertThat(read.members).isEqualTo(sample.members)
        } finally {
            folder.deleteRecursively()
        }
    }
}

/** Ce que les tests ci-dessus cherchent dans une classe compilée ; jamais exécuté. */
@Suppress("unused", "UNUSED_PARAMETER")
internal class Sample : Parent() {
    class Inner

    val before = "avant"
    val long = 1_234_567_890_123L
    val double = 0.123
    val after = "après"
    val accents = "accentuée : é, et 𝄞 hors du plan de base"

    fun declares(archive: ZipFile, locales: List<Locale>, states: Array<Thread.State>, block: () -> Unit) = Unit

    fun calls(): String {
        System.out.flush()
        return File("nom").name
    }

    fun refers(files: List<File>) = files.map(File::canRead)

    fun inherits() = inherited
}

internal open class Parent {
    val inherited: Int get() = hashCode()
}
