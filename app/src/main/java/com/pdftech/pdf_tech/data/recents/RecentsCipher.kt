package com.pdftech.pdf_tech.data.recents

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val PROVIDER = "AndroidKeyStore"

private fun androidKeyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

/**
 * Le chiffrement des récents : AES-256-GCM, par une clé que le Keystore d'Android garde et ne rend pas (D-065, A5). Une
 * bibliothèque n'apporterait que ces trois appels.
 *
 * Deux échecs à ne pas confondre : la clé n'est plus là, ou le contenu n'est pas d'elle, et rien ne le relira jamais
 * ([open] rend nul) ; le Keystore ne répond pas, et l'exception passe : l'essai suivant peut réussir.
 */
internal class RecentsCipher(private val keyStore: () -> KeyStore = ::androidKeyStore) {
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
        cipher.updateAAD(PURPOSE)
        // Le Keystore choisit lui-même le vecteur d'initialisation, et refuserait le nôtre.
        return cipher.iv + cipher.doFinal(plain)
    }

    /** Le contenu de [sealed], ou nul si plus rien ne peut le relire. */
    fun open(sealed: ByteArray): ByteArray? {
        val key = existingKey()
        if (key == null || sealed.size < IV_BYTES + TAG_BITS / Byte.SIZE_BITS) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(PURPOSE)
        return try {
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (expected: BadPaddingException) {
            null
        }
    }

    private fun existingKey(): SecretKey? = keyStore().getKey(ALIAS, null) as SecretKey?

    private fun newKey(): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    companion object {
        const val ALIAS = "pdf_tech_recents"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12

        /** Authentifié avec le contenu : rien d'autre, scellé un jour par la même clé, ne passera pour des récents. */
        private val PURPOSE = "recents".toByteArray()
    }
}
