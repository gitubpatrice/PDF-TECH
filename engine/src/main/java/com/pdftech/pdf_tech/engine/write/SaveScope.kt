package com.pdftech.pdf_tech.engine.write

/**
 * Ce que [SavePlan.save] reçoit de son étape : de quoi s'annuler et dire où il en est (R-09, D-060 décision 8), comme
 * l'outil reçoit `job.ModifyScope`. La tâche rapporte son avancée aux phases de l'étape. Déclaré ici : `write` ne
 * dépend pas de `job`.
 */
internal interface SaveScope {
    /** Sort de l'enregistrement par `JobCancelledException` si la tâche est annulée. */
    fun checkpoint()

    /** En incrémental, l'empreinte des objets d'avant la modification est prise. */
    fun fingerprinted()

    /** En incrémental, la modification faite, les objets qu'elle a changés sont relevés. */
    fun compared()

    /**
     * L'écriture en est à [units] unités de [SaveSize.writeUnits] : les octets écrits d'un ajout, les objets écrits
     * d'une réécriture.
     */
    fun written(units: Long)
}
