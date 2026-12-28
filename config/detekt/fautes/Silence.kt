// attendu : MagicNumber
// Ce que les réglages permettent, et que le jeu par défaut signalerait ; la dernière ligne prouve que ce fichier est lu.

import androidx.compose.runtime.Composable
import javax.inject.Inject

@Composable
fun Panel(title: String, text: String, action: String, first: () -> Unit, second: () -> Unit, third: () -> Unit) {
    listOf(first, second, third).forEach { it() }
    show("a0")
    show("a1")
    show("a2")
    show("a3")
    show("a4")
    show("a5")
    show("a6")
    show("a7")
    show("a8")
    show("a9")
    show("a10")
    show("a11")
    show("a12")
    show("a13")
    show("a14")
    show("a15")
    show("a16")
    show("a17")
    show("a18")
    show("a19")
    show("a20")
    show("a21")
    show("a22")
    show("a23")
    show("a24")
    show("a25")
    show("a26")
    show("a27")
    show("a28")
    show("a29")
    show("a30")
    show("a31")
    show("a32")
    show("a33")
    show("a34")
    show("a35")
    show("a36")
    show("a37")
    show("a38")
    show("a39")
    show("a40")
    show("a41")
    show("a42")
    show("a43")
    show("a44")
    show("a45")
    show("a46")
    show("a47")
    show("a48")
    show("a49")
    show("a50")
    show("a51")
    show("a52")
    show("a53")
    show("a54")
    show("a55")
    show("a56")
    show("a57")
    show("a58")
    show("a59")
    show("a60")
    show(title + text + action)
}

class Store @Inject constructor(
    val a: String,
    val b: String,
    val c: String,
    val d: String,
    val e: String,
    val f: String,
    val g: String,
)

/** Une ligne de plus de 100 caractères, et de moins de 140 : la largeur de ktlint, puis la nôtre. */
fun show(text: String, before: String = "avant tout le reste du texte", after: String = "après tout le reste") = before + text + after

@Suppress("TooGenericExceptionCaught") // Une place de la liste fermée (R-22).
fun attempt(block: () -> Unit): Boolean = try {
    block()
    true
} catch (error: Exception) {
    error.message == null
}

fun read(value: Int) = value * 37
