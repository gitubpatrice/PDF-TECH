// attendu : ImportOrdering
// Du jeu `formatting` : la preuve que son plugin est chargé.

import java.io.IOException
import java.io.File

fun open(file: File) = if (file.canRead()) file else throw IOException(file.name)
