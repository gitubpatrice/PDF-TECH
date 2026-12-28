package com.pdftech.pdf_tech.data.legacy

import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import java.security.GeneralSecurityException
import java.util.Base64

/** Ce que la 1.x gardait : par clé Dart, sa valeur. [isWhole] est faux si une entrée au moins n'a pas pu se lire. */
internal class FlutterValues(val texts: Map<String, String>, val isWhole: Boolean)

/** Déchiffre les entrées du stockage de la 1.x, déjà lues, par ses deux primitives. */
internal class FlutterStorageDecoder(private val names: DeterministicAead, private val values: Aead) {
    /**
     * Une entrée illisible ne coûte qu'elle-même. En est une aussi celle qui porte le préfixe du plugin EN CLAIR : son mode de
     * repli, quand le Keystore lui a manqué ; aucune n'a jamais été vue.
     */
    fun decode(entries: Map<String, *>): FlutterValues {
        val ours = entries - FlutterStorageFormat.NAMES_KEYSET - FlutterStorageFormat.VALUES_KEYSET
        val texts = ours.mapNotNull { (name, value) -> entry(name, value as? String) }.toMap()
        return FlutterValues(texts, isWhole = texts.size == ours.size)
    }

    private fun entry(name: String, value: String?): Pair<String, String>? = try {
        val base64 = Base64.getDecoder()
        val plainName = String(names.decryptDeterministically(base64.decode(name), FlutterStorageFormat.FILE.toByteArray()))
        val text = value?.let { FlutterStorageFormat.textOf(values.decrypt(base64.decode(it), name.toByteArray())) }
        val isOurs = plainName.startsWith(FlutterStorageFormat.KEY_PREFIX)
        if (isOurs && text != null) plainName.removePrefix(FlutterStorageFormat.KEY_PREFIX) to text else null
    } catch (expected: GeneralSecurityException) {
        null
    } catch (expected: IllegalArgumentException) {
        null // Pas du Base64.
    }
}
