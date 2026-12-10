package com.pdftech.pdf_tech.engine.document

import java.io.IOException

/**
 * Le disque s'est rempli pendant une écriture du moteur, reconnu sans l'`errno` qui le dirait (le filet de
 * [diskNearlyFull]). Comme toute erreur que [meansDiskFull] reconnaît, `service` en fait l'échec `StorageFull` (D-057,
 * §7).
 */
internal class DiskFullException(cause: IOException) : IOException(cause)
