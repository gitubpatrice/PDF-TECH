package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSName

/**
 * Ce que PdfBox garde des documents dans ses tables statiques, d'une tâche à l'autre, tant que `:pdf` vit (D-060, F4) :
 * chaque nom qu'il analyse (`COSName.nameMap`), jamais retiré. Un document de noms tous distincts en remplirait le tas,
 * et un manque de mémoire ne dirait plus ce qui manque au document de la tâche.
 *
 * Bytecode de PdfBox-Android 2.0.27.0 relu par `javap` :
 * - `clearResources` ne vide que `nameMap` : les constantes restent dans `commonNameMap`, où `getPDFName` cherche
 *   d'abord ;
 * - un nom recréé est égal à l'ancien : `equals` et `hashCode` sont ceux de la chaîne. Les noms statiques du moteur
 *   restent trouvés dans les dictionnaires, et aucune comparaison de deux noms non constants par `==` n'est sur les
 *   chemins de Pivoter. Chaque outil à venir relira de même les siens ;
 * - les autres collections statiques qu'il remplit sont bornées par ce que porte la bibliothèque (polices standard,
 *   CMap prédéfinies, vocabulaires CFF), sauf `Operator.operators`, que remplit l'analyse d'un flux de contenu :
 *   aucun outil n'en analyse encore. Le premier qui le fera devra la vider aussi, ou faire relancer `:pdf`.
 */
internal object PdfBoxCaches {
    /** Oublie ce que les documents des tâches finies y ont laissé. Sur le fil de la voie « outil », entre deux tâches. */
    fun clear() = COSName.clearResources()
}
