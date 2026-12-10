package com.pdftech.pdf_tech.engine.write

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Ce qu'un outil annonce, avant de modifier un document, de ce qu'il y changera (R-20, D-060, décision 7). La borne de
 * la sortie s'en tire sans rien écrire ([SavePlan.outputBytes]), et l'enregistrement incrémental vérifie que la
 * modification n'a rien fait écrire d'autre ([SavePlan.save]).
 *
 * @property touched les dictionnaires et les tableaux existants qu'il changera, par identité. Ce qui s'en écrit se
 *   déduit de la règle de [ChangeTracker] : les objets numérotés qui les portent, chacun en entier, tel qu'il est avant
 *   la modification.
 * @property addedBytes ce que la modification y ajoute au plus, en octets écrits : les entrées qu'elle pose sur les
 *   objets annoncés, et les objets neufs, chacun avec son en-tête et ses deux entrées de table (un fichier hybride en a
 *   deux). Un objet neuf n'a pas de porteur dans le document d'avant la modification : la borne ne le voit pas.
 */
internal class Revision(val touched: Collection<COSBase>, val addedBytes: Long) {
    init {
        require(addedBytes >= 0) { "une révision n'ajoute pas un nombre négatif d'octets : $addedBytes" }
        require(touched.all { it is COSDictionary || it is COSArray }) { "un outil annonce des dictionnaires ou des tableaux" }
    }
}

/**
 * Ce qu'un outil fait d'un document à l'enregistrement ([SavePlan.save]) : la [revision] qu'il a annoncée avant, et la
 * modification qu'il y applique ([apply]). Les deux viennent de l'outil, et vont ensemble : l'enregistrement
 * incrémental vérifie que l'une contient l'autre.
 */
internal class Edit(val revision: Revision, val apply: (PDDocument) -> Unit)
