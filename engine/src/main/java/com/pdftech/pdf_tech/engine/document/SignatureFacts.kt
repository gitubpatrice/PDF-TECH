package com.pdftech.pdf_tech.engine.document

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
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
 * ni validation cryptographique (la règle ne lit que la structure). Repris du prototype (`save/SignatureFacts.kt`).
 *
 * Les deux sens de « signé » portent deux noms (R-15) : [hasDigitalSignature], une signature d'auteur, qu'une
 * réécriture complète détruirait (D-049) ; [hasUsageRightsOnly], une signature de permissions sans signature
 * d'auteur (droits d'usage d'Adobe), que la compression refuse aussi de perdre (P3).
 */
internal class SignatureFacts(
    /**
     * Les champs signature remplis (`/V`, quel qu'il soit : un `/V` mal formé compte, par prudence, comme dans P3) ;
     * un champ vide ne signe rien.
     */
    val signatures: Int,
    /** Le `P` de la certification (`/Perms /DocMDP`), 2 s'il n'est pas écrit ; nul sans certification. */
    val certification: Int?,
    /** Les verrous des champs signés : leur `/Lock` et chaque transformation FieldMDP de leur signature. */
    val locks: List<FieldLock>,
    /** Droits d'usage d'Adobe (`/Perms /UR3` ou `/UR`) : la signature d'Adobe sur les fonctions de Reader. */
    val usageRights: Boolean,
    /** `SigFlags` « ajouts seulement » (bit 2) : le document annonce qu'il ne se modifie que par ajout. */
    val appendOnly: Boolean,
    /** `/Perms` présent, quel qu'en soit le contenu. */
    val hasPermissions: Boolean,
) {
    /** Signé au sens de D-049 : une signature d'auteur, qu'une réécriture complète détruirait. */
    val hasDigitalSignature: Boolean get() = signatures > 0 || certification != null || appendOnly

    /** `/Perms` sans signature d'auteur : droits d'usage, ou une entrée inconnue, comptée par prudence (P3). */
    val hasUsageRightsOnly: Boolean get() = hasPermissions && !hasDigitalSignature

    fun isLocked(field: String): Boolean = locks.any { it.locks(field) }

    companion object {
        fun read(document: PDDocument): SignatureFacts {
            val catalog = document.documentCatalog.cosObject
            val permissions = catalog.getCOSDictionary(COSName.PERMS)
            val form = document.acroFormAsIs()
            val signed = form?.fieldTree?.filterIsInstance<PDSignatureField>()
                ?.filter { it.cosObject.getDictionaryObject(COSName.V) != null }.orEmpty()
            return SignatureFacts(
                signatures = signed.size,
                certification = permissions?.getCOSDictionary(COSName.DOCMDP)?.let(::certificationLevel),
                locks = signed.flatMap(::locksOf),
                usageRights = permissions != null && (permissions.containsKey(UR3) || permissions.containsKey(UR)),
                appendOnly = form?.isAppendOnly == true,
                hasPermissions = catalog.containsKey(COSName.PERMS),
            )
        }

        /** Le `P` de la première transformation DocMDP de la signature de certification ; 2 par défaut (tableau 254). */
        private fun certificationLevel(signature: COSDictionary): Int =
            transformParameters(signature, COSName.DOCMDP).firstOrNull()?.getInt(COSName.P, DEFAULT_CERTIFICATION)
                ?: DEFAULT_CERTIFICATION

        /**
         * Le `/Lock` du champ, puis chaque référence FieldMDP de sa signature : une signature peut en porter plusieurs
         * (mesuré : `limites/verrous-multiples`, dont la seconde était perdue quand seule la première se lisait).
         */
        private fun locksOf(field: PDSignatureField): List<FieldLock> {
            val signature = field.cosObject.getCOSDictionary(COSName.V)
            val fieldMdp = signature?.let { transformParameters(it, FIELD_MDP) }.orEmpty()
            return listOfNotNull(field.cosObject.getCOSDictionary(LOCK)?.let(::lockOf)) + fieldMdp.map(::lockOf)
        }

        /** Les paramètres de chaque référence de [signature] dont la méthode est [method] ; nul où il n'y en a pas. */
        private fun transformParameters(signature: COSDictionary, method: COSName): List<COSDictionary?> {
            val references = signature.getCOSArray(COSName.REFERENCE) ?: return emptyList()
            return (0 until references.size())
                .mapNotNull { references.getObject(it) as? COSDictionary }
                .filter { it.getCOSName(COSName.TRANSFORM_METHOD) == method }
                .map { it.getCOSDictionary(COSName.TRANSFORM_PARAMS) }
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

        private const val DEFAULT_CERTIFICATION = 2
        private val UR3: COSName = COSName.getPDFName("UR3")
        private val UR: COSName = COSName.getPDFName("UR")
        private val LOCK: COSName = COSName.getPDFName("Lock")
        private val ACTION: COSName = COSName.getPDFName("Action")
        private val INCLUDE: COSName = COSName.getPDFName("Include")
        private val EXCLUDE: COSName = COSName.getPDFName("Exclude")
        private val FIELD_MDP: COSName = COSName.getPDFName("FieldMDP")
    }
}
