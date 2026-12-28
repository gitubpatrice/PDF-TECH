package com.pdftech.pdf_tech.architecture

/**
 * Une règle de structure (docs/03-ARCHITECTURE.md §15) : ce que des classes ne doivent pas nommer, où, et les exceptions.
 *
 * Aucune ligne n'y est morte (D-064, A5) : le test exige que chaque interdit soit vu dans une classe fautive, que chaque
 * exception serve, et que chaque endroit nommé existe. Une faute de frappe dans une liste se verrait donc.
 */
@Suppress("LongParameterList") // Une règle est une donnée : chaque ligne se nomme, et la plupart se taisent.
class Rule(
    /** Son numéro dans l'architecture : `R-05`. */
    val id: String,
    /** Les paquets jugés, chacun avec ceux qu'il contient, ou des classes ; vide, tout. */
    private val inside: Set<String> = emptySet(),
    /** Les paquets à qui la chose revient. */
    private val outside: Set<String> = emptySet(),
    /** Des classes, avec leurs classes imbriquées ; ou un paquet entier, fini par un point. */
    private val classes: List<String> = emptyList(),
    /** Des membres, `propriétaire.nom` ; ou `*.nom`, quel que soit le type sur lequel Kotlin les appelle. */
    private val members: List<String> = emptyList(),
    /** Des chaînes constantes, entières. */
    private val strings: List<String> = emptyList(),
    /** Les classes de premier niveau exemptées, chacune de ses seuls interdits. */
    private val exceptions: Map<String, Exemption> = emptyMap(),
) {
    val bans: Set<String> get() = (classes + members + strings.map(::quoted)).toSet()

    /** [name], une classe, est jugée par cette règle ; une exception l'est aussi, et [breaches] la laisse passer. */
    fun judges(name: String): Boolean =
        (inside.isEmpty() || inside.any { name.isIn(it) }) && outside.none { name.isIn(it) }

    /** Ce que [file] nomme malgré l'interdit, où qu'elle soit. */
    fun bansNamedBy(file: ClassFile): List<String> =
        classes.filter { banned -> file.classes.any { it.isOrIsInside(banned) } } +
            members.filter { banned -> file.members.any { it.isMember(banned) } } +
            strings.filter { it in file.strings }.map(::quoted)

    /** Les fautes de [files], une ligne chacune. */
    fun breaches(files: List<ClassFile>): List<String> = files.filter { judges(it.name) }.flatMap { file ->
        val spared = exceptions[file.outer]?.bans.orEmpty().toSet()
        (bansNamedBy(file) - spared).map { "$id : ${file.name} nomme $it" }
    }

    /** Ce que les exceptions n'exemptent pas : la classe n'existe plus, ou ne nomme plus cet interdit. */
    fun idleExceptions(files: List<ClassFile>): List<String> = exceptions.flatMap { (name, exemption) ->
        val named = files.filter { it.outer == name && judges(it.name) }.flatMap(::bansNamedBy).toSet()
        (exemption.bans.toSet() - named).map { "$name pour $it" }
    }

    /** Les endroits que cette règle nomme et où [files] n'a aucune classe. */
    fun unknownPlaces(files: List<ClassFile>): Set<String> =
        (inside + outside).filterNot { named -> files.any { it.name.isIn(named) } }.toSet()

    private fun quoted(text: String) = "« $text »"
}

/** Ce qu'une règle permet à une classe, et pourquoi : [bans], écrits comme dans la règle. */
class Exemption(val reason: String, vararg val bans: String)

/** Cette classe est [place], ou une de ses classes imbriquées ; ou elle est dans ce paquet, ou dans un des siens. */
private fun String.isIn(place: String) = this == place || startsWith("$place.") || startsWith("$place$")

private fun String.isOrIsInside(banned: String) =
    if (banned.endsWith('.')) startsWith(banned) else this == banned || startsWith("$banned$")

/** Appelée avec ses valeurs par défaut, une fonction de Kotlin passe par sa jumelle `nom$default`. */
private fun String.isMember(banned: String): Boolean {
    val called = removeSuffix("\$default")
    return if (banned.startsWith("*.")) called.endsWith(banned.drop(1)) else called == banned
}
