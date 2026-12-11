package com.pdftech.pdf_tech.engine.write

/**
 * Un enregistrement jamais annulé, dont l'avancée est notée pour les tests JVM et instrumentés (`src/sharedTest`).
 */
internal class RecordedSaveScope : SaveScope {
    /** Les empreintes et comparaisons, dans l'ordre, et la première écriture : [FINGERPRINTED], [COMPARED], [WRITING]. */
    val steps = mutableListOf<String>()

    /** Chaque avancée de l'écriture, en unités de [SaveSize.writeUnits]. */
    val units = mutableListOf<Long>()

    override fun checkpoint() = Unit

    override fun fingerprinted() {
        steps += FINGERPRINTED
    }

    override fun compared() {
        steps += COMPARED
    }

    override fun written(units: Long) {
        if (this.units.isEmpty()) steps += WRITING
        this.units += units
    }

    companion object {
        const val FINGERPRINTED = "empreinte"
        const val COMPARED = "comparaison"
        const val WRITING = "écriture"
    }
}
