package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField

/** Les champs qu'une signature verrouille (FieldMDP, ISO 32000-1 §12.8.2.4 ; `/Lock`, tableau 233). */
internal sealed interface FieldLock {
    fun locks(field: String): Boolean

    data object All : FieldLock {
        override fun locks(field: String) = true
    }

    data class Include(val fields: Set<String>) : FieldLock {
        override fun locks(field: String) = field in fields
    }

    data class Exclude(val fields: Set<String>) : FieldLock {
        override fun locks(field: String) = field !in fields
    }
}

/**
 * Ce que le document dit de ses signatures, lu tel quel (D-035) : ni `getAcroForm()`, qui modifierait le document,
 * ni validation cryptographique (la règle ne lit que la structure). Repris du prototype (`save/SignatureFacts.kt`),
 * étendu par D-056 (docs/03-ARCHITECTURE.md R-15) : le verrou des signatures d'approbation, et la prudence sur ce
 * qu'une signature permet encore (un `P` illisible compte comme 1, un `/DocMDP` mal formé comme une certification qui
 * ne permet rien). Lecture jumelle, en Python, pour l'oracle : `tools/make_corpus.py` (`read_facts`).
 */
internal class SignatureFacts(
    /**
     * Les champs signature remplis (`/V`, quel qu'il soit : un `/V` mal formé compte, par prudence, comme dans P3) ;
     * un champ vide ne signe rien.
     */
    val signatures: Int,
    /** Le `P` de la certification (`/Perms /DocMDP`), lu par prudence ; nul sans certification. */
    val certification: Int?,
    /**
     * Le `P` le plus strict des signatures d'approbation, hors de celle de la certification : le `/Lock /P` de leur
     * champ (PDF 2.0) et celui de chaque transformation FieldMDP ou DocMDP de leur signature (Acrobat) ; nul si
     * aucune n'en porte.
     */
    val signatureLock: Int?,
    /** Les verrous des champs signés : leur `/Lock` et chaque transformation FieldMDP de leur signature. */
    val locks: List<FieldLock>,
    /** Droits d'usage d'Adobe (`/Perms /UR3` ou `/UR`) : la signature d'Adobe sur les fonctions de Reader. */
    val usageRights: Boolean,
    /** `SigFlags` « ajouts seulement » (bit 2) : le document annonce qu'il ne se modifie que par ajout. */
    val appendOnly: Boolean,
) {
    /**
     * Signé au sens de D-049 et D-056 : un champ signé ou une certification, une signature qu'une réécriture complète
     * détruirait. « Ajouts seulement » seul n'en est pas une.
     */
    val signed: Boolean get() = signatures > 0 || certification != null

    fun isLocked(field: String): Boolean = locks.any { it.locks(field) }

    companion object {
        fun read(document: PDDocument): SignatureFacts {
            val permissions = document.documentCatalog.cosObject.getCOSDictionary(COSName.PERMS)
            val certifying = permissions?.getDictionaryObject(COSName.DOCMDP)
            val form = document.acroFormAsIs()
            val signed = form?.fieldTree?.filterIsInstance<PDSignatureField>()
                ?.filter { it.cosObject.getDictionaryObject(COSName.V) != null }.orEmpty()
            return SignatureFacts(
                signatures = signed.size,
                certification = certifying?.let(::certificationOf),
                // PdfBox rend le même objet pour une même référence : l'identité désigne la signature de certification.
                signatureLock = signed.filter { it.cosObject.getDictionaryObject(COSName.V) !== certifying }
                    .flatMap(::lockLevelsOf).minOrNull(),
                locks = signed.flatMap(::locksOf),
                usageRights = permissions != null && (permissions.containsKey(UR3) || permissions.containsKey(UR)),
                appendOnly = form?.isAppendOnly == true,
            )
        }

        /**
         * Le `P` de la première référence DocMDP de la signature de certification ([signature]) : 2 si ses paramètres
         * ou son `P` manquent (tableau 254) ; 1, une certification qui ne permet rien, si elle est mal formée (pas un
         * dictionnaire, sans référence DocMDP, paramètres qui ne sont pas un dictionnaire) ou son `P` illisible.
         */
        private fun certificationOf(signature: COSBase): Int {
            val reference = (signature as? COSDictionary)?.let { references(it, COSName.DOCMDP).firstOrNull() }
                ?: return NO_CHANGES
            return when (val parameters = reference.getDictionaryObject(COSName.TRANSFORM_PARAMS)) {
                null -> DEFAULT_P
                is COSDictionary -> levelOf(parameters) ?: DEFAULT_P
                else -> NO_CHANGES
            }
        }

        /** Les `P` qu'une signature d'approbation impose au document : celui du `/Lock` de son champ, puis les siens. */
        private fun lockLevelsOf(field: PDSignatureField): List<Int> {
            val signature = field.cosObject.getDictionaryObject(COSName.V) as? COSDictionary
            val transforms = signature?.let { references(it, FIELD_MDP, COSName.DOCMDP) }.orEmpty()
                .mapNotNull { (it.getDictionaryObject(COSName.TRANSFORM_PARAMS) as? COSDictionary)?.let(::levelOf) }
            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::levelOf)) + transforms
        }

        /**
         * Le `P` de [parameters] tel qu'il est écrit s'il est entier (un `P` hors de 1 à 3 se juge dans la garde), 1
         * s'il ne l'est pas ; nul s'il manque.
         */
        private fun levelOf(parameters: COSDictionary): Int? =
            when (val p = parameters.getDictionaryObject(COSName.P)) {
                null -> null
                is COSInteger -> p.intValue()
                else -> NO_CHANGES
            }

        /**
         * Le `/Lock` du champ, puis chaque référence FieldMDP de sa signature : une signature peut en porter plusieurs
         * (mesuré : `limites/verrous-multiples`, dont la seconde était perdue quand seule la première se lisait).
         */
        private fun locksOf(field: PDSignatureField): List<FieldLock> {
            val signature = field.cosObject.getCOSDictionary(COSName.V)
            val fieldMdp = signature?.let { references(it, FIELD_MDP) }.orEmpty()
                .map { it.getCOSDictionary(COSName.TRANSFORM_PARAMS) }
            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::lockOf)) + fieldMdp.map(::lockOf)
        }

        /** Les références de [signature] dont la méthode est l'une de [methods], dans l'ordre du tableau. */
        private fun references(signature: COSDictionary, vararg methods: COSName): List<COSDictionary> {
            val references = signature.getCOSArray(COSName.REFERENCE) ?: return emptyList()
            return (0 until references.size())
                .mapNotNull { references.getObject(it) as? COSDictionary }
                .filter { it.getCOSName(COSName.TRANSFORM_METHOD) in methods }
        }

        /**
         * `/Action` et `/Fields` ; une action inconnue ou absente (paramètres compris) verrouille tout, plutôt que de
         * laisser casser une signature.
         */
        private fun lockOf(parameters: COSDictionary?): FieldLock {
            val fields = parameters?.getCOSArray(COSName.FIELDS)?.let(::names).orEmpty()
            return when (parameters?.getCOSName(ACTION)) {
                INCLUDE -> FieldLock.Include(fields)
                EXCLUDE -> FieldLock.Exclude(fields)
                else -> FieldLock.All
            }
        }

        private fun names(array: COSArray): Set<String> =
            (0 until array.size()).mapNotNull { (array.getObject(it) as? COSString)?.string }.toSet()

        /** Le `P` d'une certification ou d'un verrou qui ne permet rien (tableau 254). */
        private const val NO_CHANGES = 1

        /** Le `P` qui n'est pas écrit (tableau 254). */
        private const val DEFAULT_P = 2
        private val UR3: COSName = COSName.getPDFName("UR3")
        private val UR: COSName = COSName.getPDFName("UR")
        private val LOCK: COSName = COSName.getPDFName("Lock")
        private val ACTION: COSName = COSName.getPDFName("Action")
        private val INCLUDE: COSName = COSName.getPDFName("Include")
        private val EXCLUDE: COSName = COSName.getPDFName("Exclude")
        private val FIELD_MDP: COSName = COSName.getPDFName("FieldMDP")
    }
}
