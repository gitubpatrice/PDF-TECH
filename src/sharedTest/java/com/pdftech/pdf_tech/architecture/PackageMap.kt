package com.pdftech.pdf_tech.architecture

/**
 * La carte des paquets d'un module (R-04 ; docs/03-ARCHITECTURE.md §2) : pour chacun, ceux qu'il peut nommer. Un paquet
 * absent de la carte est une faute : en créer un oblige à dire ce qu'il peut voir.
 *
 * Les paquets s'écrivent sous [root] ; celui de [root] lui-même est vide, et sa classe `R` des ressources est à part, [R].
 */
class PackageMap(private val root: String, private val allowed: Map<String, Set<String>>) {
    /** Les fautes de [files] : une arête que la carte ne permet pas, ou un paquet qu'elle ne connaît pas. */
    fun breaches(files: List<ClassFile>): List<String> = files.flatMap { file ->
        val home = packageOf(file.name)
        val visible = allowed[home] ?: return@flatMap listOf("R-04 : ${file.name}, d'un paquet absent de la carte")
        file.classes
            .filter { it.startsWith("$root.") && packageOf(it) != home && packageOf(it) !in visible }
            .map { "R-04 : ${file.name} nomme $it" }
    }

    /** Les paquets de la carte où [files] n'a aucune classe : renommés, ou partis. */
    fun unknownPackages(files: List<ClassFile>): Set<String> = allowed.keys - files.map { packageOf(it.name) }.toSet()

    /** Un cycle que la carte permettrait, le premier trouvé ; nul s'il n'y en a pas. */
    fun cycle(): List<String>? = allowed.keys.firstNotNullOfOrNull { cycleFrom(listOf(it)) }

    private fun cycleFrom(path: List<String>): List<String>? = allowed[path.last()].orEmpty().firstNotNullOfOrNull { next ->
        when (next) {
            path.first() -> path + next
            // Un cycle qui ne passe pas par le départ se trouve en partant de lui.
            in path -> null
            else -> cycleFrom(path + next)
        }
    }

    private fun packageOf(name: String): String {
        val local = name.removePrefix("$root.")
        return if (local.substringBefore('$') == R) R else local.substringBeforeLast('.', missingDelimiterValue = "")
    }

    companion object {
        /** Les ressources, que chacun ne nomme pas : la carte dit qui le peut. */
        const val R = "R"
    }
}
