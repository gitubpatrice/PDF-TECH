package com.pdftech.pdf_tech.architecture

/** La structure d'un module, jugée sur ses classes compilées (D-064) ; [faults] : les classes fautives de ses règles. */
class Architecture(
    private val files: List<ClassFile>,
    private val map: PackageMap,
    private val rules: List<Rule>,
    private val faults: List<ClassFile>,
) {
    /** Les fautes du module, une ligne chacune. */
    fun breaches(): List<String> = map.breaches(files) + rules.flatMap { it.breaches(files) }

    /**
     * Ce qui, dans les règles elles-mêmes, ne garde rien : un interdit qu'aucune classe fautive ne montre, une exception
     * qui n'exempte rien, un paquet qui n'existe pas, un cycle que la carte permettrait.
     */
    fun deadLines(): List<String> = rules.flatMap(::deadLinesOf) +
        map.unknownPackages(files).map { "R-04 : la carte nomme $it, qui n'a aucune classe" } +
        listOfNotNull(map.cycle()?.let { "R-04 : la carte permet le cycle ${it.joinToString(" → ")}" })

    private fun deadLinesOf(rule: Rule): List<String> {
        val shown = faults.flatMap(rule::bansNamedBy).toSet()
        return (rule.bans - shown).map { "${rule.id} : aucune classe fautive ne montre $it" } +
            rule.idleExceptions(files).map { "${rule.id} : l'exception $it n'exempte rien" } +
            rule.unknownPackages(files).map { "${rule.id} : le paquet $it n'a aucune classe" }
    }
}
