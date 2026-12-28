package com.pdftech.pdf_tech.data.legacy

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/**
 * Le format sur disque du stockage chiffré de la 1.x : flutter_secure_storage 9.2.4, donc `EncryptedSharedPreferences`
 * d'androidx dans `shared_prefs/FlutterSecureStorage.xml`. Noms en AES-SIV (donnée associée : le nom du fichier), valeurs en
 * AES-GCM (donnée associée : le nom chiffré). Les deux jeux de clés Tink sont dans le même fichier, chiffrés par la clé maître
 * du Keystore. Relevé dans le code du plugin, puis relu sur les données d'une vraie 1.13.7 (P4).
 */
internal object FlutterStorageFormat {
    /** Le nom du fichier de préférences, sans `.xml`. */
    const val FILE = "FlutterSecureStorage"

    /** L'alias de la clé maître dans le Keystore. */
    const val MASTER_KEY = "_androidx_security_master_key_"

    const val NAMES_KEYSET = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
    const val VALUES_KEYSET = "__androidx_security_crypto_encrypted_prefs_value_keyset__"

    /** Ce que le plugin met devant chaque clé Dart. */
    const val KEY_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIHNlY3VyZSBzdG9yYWdlCg_"

    /** Le type « chaîne » d'androidx, le seul que le plugin écrive. */
    private const val STRING_TYPE = 0

    /** Une valeur déchiffrée : son type sur 4 octets, sa longueur sur 4 octets, puis le texte. Nul si ce n'est pas cela. */
    fun textOf(plain: ByteArray): String? = try {
        val buffer = ByteBuffer.wrap(plain)
        val isText = buffer.getInt() == STRING_TYPE && buffer.getInt() == buffer.remaining()
        if (isText) String(plain, buffer.position(), buffer.remaining()) else null
    } catch (expected: BufferUnderflowException) {
        null
    }
}
