package com.pdftech.pdf_tech.data.recents

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val PROVIDER = "AndroidKeyStore"

private fun androidKeyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

/**
 * Le chiffrement des récents et du dernier dossier : AES-256-GCM, par une clé que le Keystore d'Android garde et ne rend pas
 * (D-065, A5). Une bibliothèque n'apporterait que ces trois appels.
 *
 * Deux échecs à ne pas confondre : la clé n'est plus là, ou le contenu n'est pas d'elle, et rien ne le relira jamais
 * ([open] rend nul) ; le Keystore ne répond pas, et l'exception passe : l'essai suivant peut réussir. Jusqu'à Android 11, une
 * panne se dit aussi « pas de clé » : une clé témoin les départage (D-066, C5).
 */
internal class RecentsCipher(private val keyStore: () -> KeyStore = ::androidKeyStore) {
    /** [plain], scellé pour [purpose] : authentifié avec lui, il ne passera jamais pour autre chose. */
    fun seal(plain: ByteArray, purpose: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey(ALIAS))
        cipher.updateAAD(purpose.toByteArray())
        // Le Keystore choisit lui-même le vecteur d'initialisation, et refuserait le nôtre.
        return cipher.iv + cipher.doFinal(plain)
    }

    /** Le contenu de [sealed], scellé pour [purpose], ou nul si plus rien ne peut le relire. */
    fun open(sealed: ByteArray, purpose: String): ByteArray? {
        val key = existingKey()
        if (key == null || sealed.size < IV_BYTES + TAG_BITS / Byte.SIZE_BITS) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(purpose.toByteArray())
        return try {
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (expected: BadPaddingException) {
            null
        }
    }

    /**
     * La clé, ou nul s'il n'y en a pas, ou plus. Lève si le Keystore ne répond pas : la croire perdue en ferait naître une autre
     * par-dessus, et tous les récents seraient perdus pour de bon.
     */
    private fun existingKey(): SecretKey? {
        find(ALIAS)?.let { return it }
        if (find(WITNESS) == null) newKey(WITNESS)
        if (find(WITNESS) == null) throw KeyStoreException("ni la clé, ni le témoin")
        // Le Keystore répond, maintenant du moins : la panne a pu finir entre les deux.
        return find(ALIAS)
    }

    private fun find(alias: String): SecretKey? = keyStore().getKey(alias, null) as SecretKey?

    private fun newKey(alias: String): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(alias, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    companion object {
        const val ALIAS = "pdf_tech_recents"

        /** Ne chiffre rien : la retrouver prouve que le Keystore répond. */
        private const val WITNESS = "pdf_tech_witness"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
    }
}
