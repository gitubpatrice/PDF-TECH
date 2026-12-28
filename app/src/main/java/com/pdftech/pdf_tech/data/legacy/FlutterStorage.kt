package com.pdftech.pdf_tech.data.legacy

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.integration.android.AndroidKeystore
import com.google.crypto.tink.subtle.Hex
import java.io.File
import java.security.GeneralSecurityException

/**
 * Le stockage chiffré de la 1.x, relu EN LECTURE SEULE (D-003) : aucune clé n'est créée, rien n'est réécrit.
 *
 * Sans l'`EncryptedSharedPreferences` d'androidx, dépréciée : son ouverture écrit des jeux de clés neufs quand elle n'en trouve
 * pas. Tink seul, dans les mêmes formats (P4).
 */
internal class FlutterStorage(private val context: Context) {
    /** Nul si la 1.x n'a rien laissé. Lève si quelque chose est là et ne se lit pas : clé maître, ou jeu de clés. */
    fun read(): FlutterValues? {
        // Une mort pendant une écriture ne laisse que la copie d'avant, `.bak`, dont Android repart.
        val file = File(context.dataDir, "shared_prefs/${FlutterStorageFormat.FILE}.xml")
        if (!file.exists() && !File("$file.bak").exists()) return null
        val entries = context.getSharedPreferences(FlutterStorageFormat.FILE, Context.MODE_PRIVATE).all
        DeterministicAeadConfig.register()
        AeadConfig.register()
        val master = masterKey()
        return FlutterStorageDecoder(
            names = keyset(entries, FlutterStorageFormat.NAMES_KEYSET, master)
                .getPrimitive(RegistryConfiguration.get(), DeterministicAead::class.java),
            values = keyset(entries, FlutterStorageFormat.VALUES_KEYSET, master)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java),
        ).decode(entries)
    }

    /** Jamais créée ici : une clé neuve ne déchiffrerait rien. */
    private fun masterKey(): Aead? =
        if (AndroidKeystore.hasKey(FlutterStorageFormat.MASTER_KEY)) {
            AndroidKeystore.getAead(FlutterStorageFormat.MASTER_KEY)
        } else {
            null
        }

    /** Un jeu de clés, en hexadécimal, chiffré par [master] ; ou en clair, le repli de Tink quand le Keystore lui manquait. */
    private fun keyset(entries: Map<String, *>, name: String, master: Aead?): KeysetHandle {
        val serialized = try {
            Hex.decode(entries[name] as? String ?: throw GeneralSecurityException("jeu de clés absent"))
        } catch (malformed: IllegalArgumentException) {
            throw GeneralSecurityException("jeu de clés illisible", malformed)
        }
        val decrypted = master?.let {
            try {
                TinkProtoKeysetFormat.parseEncryptedKeyset(serialized, it, ByteArray(0), RegistryConfiguration.get())
            } catch (expected: GeneralSecurityException) {
                null
            }
        }
        return decrypted
            ?: TinkProtoKeysetFormat.parseKeyset(serialized, InsecureSecretKeyAccess.get(), RegistryConfiguration.get())
    }
}
