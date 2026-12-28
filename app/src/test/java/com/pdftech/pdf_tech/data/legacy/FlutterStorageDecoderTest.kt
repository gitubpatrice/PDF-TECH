package com.pdftech.pdf_tech.data.legacy

import com.google.common.truth.Truth.assertThat
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.daead.PredefinedDeterministicAeadParameters
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.Base64

/** Le décodeur, sur de vraies primitives Tink. Le format, lui, se prouve contre la bibliothèque du plugin ([FlutterStorage]). */
class FlutterStorageDecoderTest {
    private val names = newNames()
    private val values = newValues()
    private val decoder = FlutterStorageDecoder(names, values)

    @Test
    fun `every entry is read, the two keysets apart`() {
        val keysets = mapOf(FlutterStorageFormat.NAMES_KEYSET to "12ab", FlutterStorageFormat.VALUES_KEYSET to "34cd")

        val decoded = decoder.decode(keysets + entry("theme_mode", "dark") + entry("été", "Relevé 😀") + entry("vide", ""))

        assertThat(decoded.texts).containsExactly("theme_mode", "dark", "été", "Relevé 😀", "vide", "")
        assertThat(decoded.isWhole).isTrue()
    }

    @Test
    fun `an unreadable entry costs only itself, and is told`() {
        val (name, value) = entry("theme_mode", "dark")
        val unreadable = listOf(
            "pas du base64 !" to "x",
            name to "pas du base64 !",
            name to 42,
            name to null,
            name to value.dropLast(8),
            FlutterStorageFormat.KEY_PREFIX + "theme_mode" to "aXYxMjM0NTY3ODkwMTI=",
            entry("autre", "clé", FlutterStorageDecoderTest().names),
            entry("sans préfixe", "x", prefix = ""),
            entry("un entier", type = 2),
            entry("trop court", type = null),
        )

        for (entry in unreadable) {
            val decoded = decoder.decode(mapOf(entry) + entry("night", "true"))

            assertThat(decoded.texts).containsExactly("night", "true")
            assertThat(decoded.isWhole).isFalse()
        }
    }

    @Test
    fun `nothing written is nothing lost`() {
        assertThat(decoder.decode(emptyMap<String, String>()).isWhole).isTrue()
    }

    private fun entry(key: String, value: String, names: DeterministicAead = this.names, prefix: String = KEY_PREFIX) =
        sealed(prefix + key, ByteBuffer.allocate(8 + value.toByteArray().size).putInt(0).putInt(value.toByteArray().size), value, names)

    /** Une valeur qui n'est pas un texte : d'un autre [type], ou sans même la place d'en dire un. */
    private fun entry(key: String, type: Int?) =
        sealed(KEY_PREFIX + key, if (type == null) ByteBuffer.allocate(3) else ByteBuffer.allocate(8).putInt(type).putInt(0), "", names)

    /** Chiffrée comme `EncryptedSharedPreferences.putString`. */
    private fun sealed(name: String, payload: ByteBuffer, text: String, names: DeterministicAead): Pair<String, String> {
        payload.put(text.toByteArray())
        val sealedName = base64(names.encryptDeterministically(name.toByteArray(), FlutterStorageFormat.FILE.toByteArray()))
        return sealedName to base64(values.encrypt(payload.array(), sealedName.toByteArray()))
    }

    private companion object {
        const val KEY_PREFIX = FlutterStorageFormat.KEY_PREFIX

        @JvmStatic
        @BeforeAll
        fun registerPrimitives() {
            DeterministicAeadConfig.register()
            AeadConfig.register()
        }

        fun newNames(): DeterministicAead = KeysetHandle
            .generateNew(PredefinedDeterministicAeadParameters.AES256_SIV, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), DeterministicAead::class.java)

        fun newValues(): Aead = KeysetHandle
            .generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

        fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}
