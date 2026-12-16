package com.pdftech.pdf_tech.engine.pages

import android.os.Build
import com.pdftech.pdf_tech.engine.document.ArrayBytes
import com.pdftech.pdf_tech.engine.document.DecodingBudget
import com.pdftech.pdf_tech.engine.document.PdfScanner
import com.pdftech.pdf_tech.engine.document.StructureCheck
import com.pdftech.pdf_tech.engine.document.XrefEntries
import com.pdftech.pdf_tech.engine.document.XrefReading
import com.pdftech.pdf_tech.engine.document.XrefStreamEntries
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Ce que le PdfRenderer d'Android 11 à 15 ne montre pas d'une révision (D-061, E4) : le nouvel état d'un objet qu'une
 * section plus ancienne déclare compressé, quand la révision est une table classique. Son PDFium garde l'objet du flux
 * d'objets, et ne montre donc ni une rotation ajoutée par Pivoter à un document signé, ni ce qu'une signature a
 * changé. Mesuré le 2026-12-16 sur onze formes de révision : aucune forme standard ne passe ; Android 8, 10 et 16,
 * qpdf et PDFium récent lisent la révision. La sortie reste celle de tous les signataires ; l'affichage se traitera
 * dans la visionneuse (phase 5).
 */
internal object HiddenRevisions {
    /** Le PdfRenderer de cet appareil a ce défaut : mesuré sur les API 30, 31, 33, 34 et 35, pas sur les 26, 29 et 36. */
    val onThisDevice: Boolean = Build.VERSION.SDK_INT in FIRST_AFFECTED..LAST_AFFECTED

    /**
     * Les rangs, à partir de 0, des pages de [file] (ouvert avec [password]) dont une révision échappe à ce
     * PdfRenderer : celles dont une section de la chaîne déclare le dictionnaire compressé, même redéfini depuis en
     * clair (le PDFium d'Android 11 à 15 garde la première déclaration), dans un fichier dont la dernière section est
     * une table classique. PdfBox y écrit alors sa révision en table classique (il suit le type de la dernière
     * section) ; après une table en flux, en flux, que ce PdfRenderer lit.
     */
    fun pagesOf(file: File, password: String = ""): Set<Int> {
        PDDocument.load(file, password).use { document ->
            val cos = document.document
            if (cos.isXRefStream) return emptySet()
            val stored = storedNumbers(file)
            val compressed = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
            cos.xrefTable.keys.filter { it.number in stored }.mapTo(compressed) { cos.getObjectFromPool(it).`object` }
            return document.pages.withIndex().filter { (_, page) -> page.cosObject in compressed }.mapTo(HashSet()) { it.index }
        }
    }

    /**
     * Les numéros des objets qu'une section de la chaîne de [file] déclare compressés (entrées de type 2), lus par la
     * passe d'avant PdfBox ([StructureCheck.chain], puis chaque section comme `ObjectCount` la lit).
     */
    private fun storedNumbers(file: File): Set<Long> {
        val source = ArrayBytes(file.readBytes())
        val stored = HashSet<Long>()
        val collector = object : XrefEntries {
            override val wantsMore = true

            override fun filed(number: Long, offset: Long) = Unit

            override fun stored(number: Long, stream: Long) {
                stored += number
            }

            override fun free(number: Long) = Unit
        }
        for (section in StructureCheck.chain(source).sections) {
            val entries = section.entries ?: continue
            val read = if (section.isStream) {
                XrefStreamEntries.read(source, section.dictionary, entries, collector, DecodingBudget(Long.MAX_VALUE)) ==
                    XrefReading.READ
            } else {
                PdfScanner(source, entries).tableEntries(collector)
            }
            check(read) { "${file.name} : une section de références ne se lit pas" }
        }
        return stored
    }

    private const val FIRST_AFFECTED = Build.VERSION_CODES.R
    private const val LAST_AFFECTED = Build.VERSION_CODES.VANILLA_ICE_CREAM
}
