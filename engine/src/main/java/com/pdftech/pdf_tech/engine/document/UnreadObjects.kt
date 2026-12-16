package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSObjectKey

/**
 * Les objets qu'un document désigne et que PdfBox n'a pas pu lire (D-060, décision 1).
 *
 * En mode tolérant, `COSParser.parseObjectStream` avale l'échec d'un flux d'objets (un filtre en double, que
 * `COSInputStream.create` refuse ; un flux abîmé) : ses membres gardent une cible nulle, et l'ouverture réussit. Les
 * deux écritures les écriraient `null`, et la page perdrait en silence ce qu'ils portaient.
 *
 * Seul un membre de flux d'objets compte (une position négative dans la table de PdfBox, l'opposé du numéro du
 * flux). Un objet écrit à sa position qui reste nul est vide (`N 0 obj endobj` : `parseDirObject` rend nul devant
 * `endobj`, relu par `javap`), et PDFium le lit nul lui aussi : l'écrire `null` ne perd rien. Un membre que la table
 * attribue à un flux qui ne le contient pas ne se distingue pas, sans décoder le flux une seconde fois, d'un membre
 * dont le flux a échoué : il est compté, un refus de trop sur un fichier mal formé plutôt qu'une perte.
 *
 * Une référence qui porte une génération que la table ne déclare pas pour son numéro compte aussi (D-061, E4, D11).
 * PDFium lit un objet par son seul numéro ; PdfBox cherche le numéro et la génération, et n'y trouve rien (`COSNull`).
 * Les écritures écriraient alors `null` ce que PdfRenderer montrait : une page y perdrait son contenu, et sa `/Rotate`
 * serait lue fausse (mesuré sous Android 8 et 14 : `/Rotate 5 1 R` y affiche l'objet `5 0`). Une référence à un
 * numéro que la table ne déclare pas est nulle pour tous les lecteurs : rien ne s'y perd.
 */
internal object UnreadObjects {

    /**
     * Vrai si, depuis [roots], une référence désigne un membre de flux d'objets que PdfBox n'a pas lu, ou un objet par
     * une autre génération que la sienne. [xref] est la table de PdfBox (`COSDocument.xrefTable`) ; [checkpoint] à
     * chaque objet parcouru.
     *
     * Les racines sont celles que PdfBox a chargées en entier à l'analyse (`/Root`, `/Info`, `/Encrypt`) : ailleurs,
     * une cible nulle peut n'être qu'un objet que rien n'a demandé.
     */
    fun anyUnder(roots: List<COSBase?>, xref: Map<COSObjectKey, Long>, checkpoint: () -> Unit): Boolean {
        val declaredNumbers = lazy { xref.keys.mapTo(HashSet()) { it.number } }
        val seen = identitySet<COSObject>()
        val pending = ArrayDeque<COSBase>()
        roots.forEach { pending.addContainer(it) }
        while (pending.isNotEmpty()) {
            checkpoint()
            when (val item = pending.removeLast()) {
                is COSObject -> when {
                    !seen.add(item) -> Unit
                    isLost(item, xref, declaredNumbers) -> return true
                    else -> pending.addContainer(item.`object`)
                }
                is COSDictionary -> item.values.forEach { pending.addContainer(it) }
                is COSArray -> item.forEach { pending.addContainer(it) }
            }
        }
        return false
    }

    /** Ce qui peut contenir une référence : un nom, un nombre ou une chaîne n'en contient pas. */
    private fun ArrayDeque<COSBase>.addContainer(base: COSBase?) {
        if (base is COSObject || base is COSDictionary || base is COSArray) addLast(base)
    }

    /**
     * Si PdfBox n'a pas lu ce que [reference] désigne, quand PDFium le lit : un membre de flux d'objets resté sans cible
     * (une position négative dans [xref], l'opposé du numéro du flux), ou un objet désigné par une génération que [xref]
     * ne déclare pas, pour un numéro qu'elle déclare ([declaredNumbers], calculés au premier besoin).
     */
    private fun isLost(reference: COSObject, xref: Map<COSObjectKey, Long>, declaredNumbers: Lazy<Set<Long>>): Boolean {
        val position = xref[COSObjectKey(reference)] ?: return reference.objectNumber in declaredNumbers.value
        return reference.`object` == null && position < 0L
    }
}
