package com.pdftech.pdf_tech.architecture

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

private const val RAW = "\"\"\""

/** Le lecteur de sources : ce qui est du code, ce qui est un littéral, ce qui n'est qu'un commentaire. */
class KotlinSourceTest {
    @Test
    fun `comments are neither code nor literals`() {
        val source = KotlinSource("a // \"x\"\nb /* \"y\" /* imbriqué */ encore */ c // fin")
        assertThat(source.code.split(Regex("\\s+")).filter { it.isNotEmpty() }).containsExactly("a", "b", "c").inOrder()
        assertThat(source.literals).isEmpty()
    }

    @Test
    fun `a literal leaves the code, whatever it holds`() {
        val source = KotlinSource("""f("// pas un commentaire", "un \" guillemet", "", 'c', '"', '\'')""")
        assertThat(source.code).isEqualTo("""f("", "", "", , , )""")
        assertThat(source.literals).containsExactly("// pas un commentaire", "un \\\" guillemet", "").inOrder()
    }

    @Test
    fun `a raw literal keeps its backslashes and its quotes`() {
        val source = KotlinSource("f($RAW\\s \"mot\"\n fin\\$RAW) + g")
        assertThat(source.literals).containsExactly("\\s \"mot\"\n fin\\")
        assertThat(source.code).isEqualTo("f(\"\") + g")
    }

    @Test
    fun `a raw literal may end with a quote of its own`() {
        val source = KotlinSource("f(${RAW}dit \"oui\"$RAW, 1)")
        assertThat(source.literals).containsExactly("dit \"oui\"")
        assertThat(source.code).isEqualTo("f(\"\", 1)")
    }

    /** Un littéral dans un modèle dans un littéral, une accolade de lambda dans le modèle. */
    @Test
    fun `a template holds code, which may hold literals`() {
        val source = KotlinSource("""x = "a ${'$'}{list.map { it + "b" }} c" + y""")
        assertThat(source.literals).containsExactly("b", "a ${'$'}{list.map { it + \"\" }} c").inOrder()
        assertThat(source.code).isEqualTo("x = \"\" + y")
    }

    @Test
    fun `every wide catch is counted, however it is written`() {
        val wide = listOf(
            "catch (e: Exception)",
            "catch (ignored: Throwable)",
            "catch(e:RuntimeException)",
            "catch (\n    e: java.lang.IllegalStateException,\n)",
            "catch (@Suppress(\"TooGenericExceptionCaught\") e: Exception)",
            "catch (@Suppress @kotlin.Suppress() e: Exception)",
            "flow.catch { }",
            "catch (e: kotlinx.coroutines.CancellationException)",
            "catch (e: Error)",
        )
        val narrow = listOf("catch (e: IOException)", "catch (e: OutOfMemoryError)", "// catch (e: Exception)", "\"catch (e: Exception)\"")
        val files = mapOf("wide" to wide, "narrow" to narrow).mapValues { (_, lines) -> KotlinSource(lines.joinToString("\n")) }
        assertThat(files.wideCatches()).containsExactly("wide", wide.size)
    }

    @Test
    fun `a fallback is a branch of when, not any else`() {
        assertThat(KotlinSource("when (x) { A -> 1\n else -> 2 }").fallbacks()).isEqualTo(1)
        assertThat(KotlinSource("when (x) { A -> 1\n else->2 }").fallbacks()).isEqualTo(1)
        assertThat(KotlinSource("if (a) b else c // else ->\n \"else ->\"").fallbacks()).isEqualTo(0)
    }
}
