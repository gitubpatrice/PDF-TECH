package com.pdftech.pdf_tech.architecture.faults

import com.pdftech.pdf_tech.engine.contract.LimitKind
import com.pdftech.pdf_tech.engine.document.Limit
import com.tom_roush.pdfbox.cos.COSDocument
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.multipdf.Overlay
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.multipdf.PageExtractor
import com.tom_roush.pdfbox.multipdf.Splitter
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdfwriter.COSWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import java.io.File
import java.io.OutputStream

/** Chaque interdit de R-13, nommé une fois ; jamais exécuté, comme tout ce fichier. */
internal class R13 {
    fun faults() = Limit(LimitKind.PAGES, 1)
}

internal class R14 {
    fun faults(file: File, source: RandomAccessRead) =
        listOf(PDDocument.load(file), PDDocument(), PDFParser(source), Splitter(), PDFMergerUtility(), Overlay())

    fun extracted(document: PDDocument) = PageExtractor(document)
}

internal class R15 {
    fun faults(document: PDDocument, structure: COSDocument, signature: PDSignature, field: PDSignatureField) = listOf(
        COSName.PERMS,
        COSName.SIG,
        COSName.BYTERANGE,
        document.isEncrypted,
        document.encryption,
        document.currentAccessPermission,
        structure.isEncrypted,
        structure.encryptionDictionary,
        signature,
        field,
        "UR3",
        "DocMDP",
        "FieldMDP",
        "Perms",
        "ByteRange",
        "SigFlags",
        "Encrypt",
    )

    fun signatures(document: PDDocument, form: PDAcroForm) = listOf(
        COSName.SIG_FLAGS,
        COSName.DOCMDP,
        COSName.ENCRYPT,
        document.signatureDictionaries,
        document.signatureFields,
        document.lastSignatureDictionary,
        form.isSignaturesExist,
    )
}

/** Ce qu'un document écrit (R-17) ; les écritures dans un fichier sont dans [FileWrites]. */
internal class R17 {
    fun faults(document: PDDocument, output: OutputStream) {
        document.save(output)
        document.saveIncremental(output)
        COSWriter(output)
        PDFMergerUtility().destinationFileName = "sortie"
    }
}
