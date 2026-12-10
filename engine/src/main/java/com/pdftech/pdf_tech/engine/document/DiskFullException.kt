package com.pdftech.pdf_tech.engine.document

import java.io.IOException

/**
 * La place a manqué à une écriture du moteur, reconnu sans l'`errno` qui le dirait (D-059) : le plafond du débordement
 * de PdfBox atteint, un manque de place que PdfBox a avalé ([WatchedScratch]), ou Android qui ne libère pas la place
 * qu'il annonçait. Comme toute erreur que [meansDiskFull] reconnaît, `service` en fait l'échec `StorageFull` (D-057,
 * §7).
 */
internal class DiskFullException(cause: IOException) : IOException(cause)
