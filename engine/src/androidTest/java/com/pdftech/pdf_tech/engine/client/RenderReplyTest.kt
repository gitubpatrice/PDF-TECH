package com.pdftech.pdf_tech.engine.client

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Parcel
import android.os.Parcelable
import com.google.common.truth.Truth.assertThat
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.PageSize
import kotlinx.parcelize.parcelableCreator
import org.junit.Test

/** La réponse d'un rendu sur le fil (D-062, C.2), écrite et relue par le vrai `Parcel` d'Android. */
class RenderReplyTest {
    /** Chaque réponse sans image se relit telle qu'écrite. */
    @Test
    fun eachReplyWithoutAnImageIsReadAsItWasWritten() {
        val replies = listOf(
            RenderResult.PageUnrenderable,
            RenderResult.Ended,
            RenderResult.Busy,
            RenderResult.Exhausted,
            RenderResult.OverlayRefused,
        )
        for (result in replies) assertThat(crossed(result)).isEqualTo(result)
    }

    /** Une page rendue traverse avec sa taille, ses annotations et ses pixels, et l'image écrite en réponse est recyclée. */
    @Test
    fun aRenderedPageCrossesWithItsSizeAndIsRecycledBehind() {
        for (annotations in Annotations.entries) {
            val image = image()
            val expected = image.copy(Bitmap.Config.ARGB_8888, false)

            val read = crossed(RenderResult.Rendered(image, SIZE, annotations)) as RenderResult.Rendered

            assertThat(read.page).isEqualTo(SIZE)
            assertThat(read.annotations).isEqualTo(annotations)
            assertThat(read.image.sameAs(expected)).isTrue()
            assertThat(image.isRecycled).isTrue()
        }
    }

    /** Une image qui ne s'écrit pas ne laisse dans la réponse que son échec : un rang, rien de ce qui la précédait. */
    @Test
    fun anImageThatCannotBeWrittenLeavesOnlyItsFailure() {
        val unwritable = RenderResult.Rendered(image().apply { recycle() }, SIZE, Annotations.NONE)

        val written = parcelled({ RenderReply(unwritable).writeToParcel(this, 0) }) { dataSize() }

        assertThat(written).isEqualTo(Int.SIZE_BYTES)
        assertThat(crossed(unwritable)).isEqualTo(RenderResult.PageUnrenderable)
    }

    /** Une réponse dont l'image manque, ou d'un rang inconnu, est une page impossible à rendre, sans lever dans l'appli. */
    @Test
    fun aReplyThatCannotBeReadIsAnUnrenderablePage() {
        val headOfARenderedPage = 4 * Int.SIZE_BYTES
        val rendered = RenderResult.Rendered(image(), SIZE, Annotations.NONE)
        assertThat(crossed(rendered, headOfARenderedPage)).isEqualTo(RenderResult.PageUnrenderable)

        val unknown = parcelled({ writeInt(UNKNOWN) }) { parcelableCreator<RenderReply>().createFromParcel(this) }
        assertThat(unknown.result).isEqualTo(RenderResult.PageUnrenderable)
    }

    /** [result] écrit en réponse, puis relu, le `Parcel` coupé à [size] octets. */
    private fun crossed(result: RenderResult, size: Int = Int.MAX_VALUE): RenderResult = parcelled({
        RenderReply(result).writeToParcel(this, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
        if (size < dataSize()) setDataSize(size)
    }) { parcelableCreator<RenderReply>().createFromParcel(this) }.result

    private fun <T> parcelled(write: Parcel.() -> Unit, read: Parcel.() -> T): T {
        val parcel = Parcel.obtain()
        return try {
            parcel.write()
            parcel.setDataPosition(0)
            parcel.read()
        } finally {
            parcel.recycle()
        }
    }

    private fun image() = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }

    private companion object {
        val SIZE = PageSize(595f, 842f)
        const val UNKNOWN = 99
    }
}
