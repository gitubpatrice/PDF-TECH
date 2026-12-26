package com.pdftech.pdf_tech.engine.raster

import android.graphics.Bitmap
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.document.meansOutOfMemory
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Ce que lève Android quand les pixels d'une image ne s'allouent pas (D-062, C.3.3) : un manque de mémoire que
 * `meansOutOfMemory` reconnaît, sur chaque version, Android 8 compris, dont on craignait une `NullPointerException`. Un
 * rendu qui le lève épuise donc le processus (C.2), et ne passe pas pour une page impossible à rendre.
 */
class BitmapShortageTest {
    @Test
    fun anImageWhosePixelsCannotBeAllocatedIsAnOutOfMemory() {
        val thrown = assertThrows(Throwable::class.java) {
            Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).recycle()
        }

        assertThat(thrown.meansOutOfMemory()).isTrue()
    }

    private companion object {
        /** Un carré de 3,6 Go : plus qu'Android n'en alloue à une image. */
        const val SIDE = 30_000
    }
}
