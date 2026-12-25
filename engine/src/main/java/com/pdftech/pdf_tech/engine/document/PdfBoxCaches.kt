package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSName

/**
 * Ce que PdfBox garde des documents dans ses tables statiques, d'une tâche à l'autre, tant que `:pdf` vit (D-060, F4) :
 * chaque nom qu'il analyse (`COSName.nameMap`), jamais retiré. Un document de noms tous distincts en remplirait le tas,
 * et un manque de mémoire ne dirait plus ce qui manque au document de la tâche.
 *
 * Elle se vide même sous une session analysée, qui lit encore son document (D-062, C.3.2). Bytecode de PdfBox-Android
 * 2.0.27.0 relu en entier par `javap` :
 * - `clearResources` ne vide que `nameMap`, une `ConcurrentHashMap` : les constantes restent dans `commonNameMap`, où
 *   `getPDFName` cherche d'abord ;
 * - un nom recréé est égal à l'ancien : `equals` et `hashCode` sont ceux de la chaîne. Les noms statiques du moteur
 *   restent trouvés dans les dictionnaires ;
 * - aucune comparaison d'identité (`==`) n'y oppose deux noms non constants. Notre code n'en écrit pas non plus ;
 * - les autres collections statiques qu'il remplit sont bornées par ce que porte la bibliothèque (polices standard,
 *   CMap prédéfinies, vocabulaires CFF), sauf deux, que remplit la lecture d'un contenu : `Operator.operators`, chaque
 *   opérateur inconnu, et `GlyphList.uniNameToUnicodeCache`, chaque nom de glyphe que la liste n'a pas.
 *   Aucune tâche ne lit encore de contenu ; la première les videra aussi (D-062, D.2).
 */
internal object PdfBoxCaches {
    /**
     * Oublie ce que les documents y ont laissé, sur le fil de la voie « outil », entre deux tâches : à la fin de chacune,
     * et quand la place analysée se rend.
     */
    fun clear() = COSName.clearResources()
}
