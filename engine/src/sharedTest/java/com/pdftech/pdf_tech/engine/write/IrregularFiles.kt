package com.pdftech.pdf_tech.engine.write

import com.pdftech.pdf_tech.engine.document.HandWrittenPdf
import com.pdftech.pdf_tech.engine.document.HandWrittenPdf.Table
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File

/**
 * Des PDF que PdfBox lit, mais qu'il n'écrirait pas ainsi, et que l'écriture doit tenir (relecture de la décision 7,
 * D-060) : un flux plus long que son `/Length`, un `/ID` qui n'est pas deux chaînes directes.
 */
internal object IrregularFiles {

    /** Dans le catalogue de [longerThanDeclared], le flux. */
    val DATA: COSName = COSName.getPDFName("Donnees")

    /** Sur la page de [encrypted], la note. */
    val NOTE: COSName = COSName.getPDFName("Note")
    const val NOTE_TEXT = "lisible"
    const val OWNER = "proprio"
    const val USER = "lecteur"

    /** Le `/Length` du flux de [longerThanDeclared], et ce que ce flux contient. */
    const val DECLARED_LENGTH = 10L
    const val HELD_BYTES = 64 * 1024

    /**
     * Une page, et dans le catalogue ([DATA]) un flux qui déclare [DECLARED_LENGTH] octets et en contient [HELD_BYTES] :
     * ce qu'un passage en fins de ligne Windows fait aux flux binaires, en plus grand. Table classique.
     */
    fun longerThanDeclared(file: File): File {
        val held = HELD_TEXT.repeat(HELD_BYTES / HELD_TEXT.length)
        val stream = "<< /Length $DECLARED_LENGTH >>\nstream\n$held\nendstream"
        return onePage(file, trailer = "", mapOf(4 to stream), catalog = "/Donnees 4 0 R")
    }

    /**
     * Une page, [catalog] ajouté au catalogue, [trailer] au trailer, et les [objects] numérotés qu'ils désignent. Table
     * classique.
     */
    fun onePage(file: File, trailer: String, objects: Map<Int, String> = emptyMap(), catalog: String = ""): File =
        HandWrittenPdf()
            .put(1, "<< /Type /Catalog /Pages 2 0 R $catalog >>")
            .put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
            .put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
            .apply { objects.forEach { (number, body) -> put(number, body) } }
            .write(file, Table.CLASSIC, trailer)

    /**
     * Une page qui porte la note [NOTE_TEXT], chiffrée en RC4 128 bits par PdfBox, mots de passe [OWNER] et [USER],
     * avec [id] pour `/ID` (nul : celui que PdfBox crée) ; puis, dans les octets, le texte de son trailer récrit par
     * [rewrite]. La clé reste celle qu'a faite l'`/ID` d'avant.
     */
    fun encrypted(file: File, id: COSArray?, rewrite: (String) -> String): File {
        PDDocument().use { document ->
            document.addPage(PDPage().apply { cosObject.setString(NOTE, NOTE_TEXT) })
            id?.let { document.document.trailer.setItem(COSName.ID, it) }
            val policy = StandardProtectionPolicy(OWNER, USER, AccessPermission()).apply {
                encryptionKeyLength = KEY_BITS
                isPreferAES = false
            }
            document.protect(policy)
            document.save(file)
        }
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        val start = text.lastIndexOf("trailer")
        val trailer = text.substring(start)
        val rewritten = rewrite(trailer)
        check(rewritten != trailer) { "le trailer n'a pas changé : $trailer" }
        file.writeBytes((text.substring(0, start) + rewritten).toByteArray(Charsets.ISO_8859_1))
        return file
    }

    /** Ce qui remplit le flux : ni `endstream`, ni `endobj`. */
    private const val HELD_TEXT = "0123456789abcdef"
    private const val KEY_BITS = 128
}
