package com.pdftech.pdf_tech.engine.document

import com.pdftech.pdf_tech.engine.contract.Refusal
import java.io.IOException

/**
 * La mémoire de travail d'un document a atteint son plafond relatif, avant la place ([PdfMemory.ceilingBinds], D-060,
 * décision 4) : le document demande plus que sa taille ne le justifie, comme une bombe de décompression. C'est le refus
 * [exceeded], jamais un disque plein : libérer de la place n'y changerait rien, et [meansDiskFull] ne la reconnaît pas.
 * Une `IOException`, que PdfBox traite comme les autres ; [WatchedScratch] la note, et la relève même avalée.
 */
internal class TooLargeException(val exceeded: Refusal.TooLarge, cause: IOException) :
    IOException("mémoire de travail au-delà de ${exceeded.ceiling} octets", cause)
