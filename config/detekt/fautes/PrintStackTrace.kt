// attendu : PrintStackTrace
// Une trace porterait un nom de fichier (R-25).

import java.io.IOException

fun attempt(block: () -> Unit) = try {
    block()
} catch (error: IOException) {
    error.printStackTrace()
}
