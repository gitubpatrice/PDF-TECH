package com.pdftech.pdf_tech

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * La règle d'isolement du chantier (D-010), énoncée plutôt que constatée : tant que la bascule n'est pas demandée,
 * la build porte un autre identifiant que PDF Tech 1.x, et ne peut donc ni s'installer par-dessus ni lire ses
 * données. Le paquet du code, lui, reste celui de l'appli publiée (D-014).
 */
class IsolationTest {
    @Test
    fun `the port lives beside PDF Tech 1-x unless the switch is asked`() {
        val expected = if (BuildConfig.REPLACES_FLUTTER_APP) {
            BuildConfig.FLUTTER_APPLICATION_ID
        } else {
            BuildConfig.FLUTTER_APPLICATION_ID + ".next"
        }

        assertThat(BuildConfig.APPLICATION_ID).isEqualTo(expected)
    }

    @Test
    fun `the code keeps the package of the published app`() {
        assertThat(MainActivity::class.java.name).isEqualTo(BuildConfig.FLUTTER_APPLICATION_ID + ".MainActivity")
    }
}
