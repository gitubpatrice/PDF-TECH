package com.pdftech.pdf_tech.engine.client

import android.graphics.Bitmap
import android.os.Parcel
import android.os.Parcelable
import com.pdftech.pdf_tech.engine.contract.Annotations
import com.pdftech.pdf_tech.engine.contract.InputRef
import com.pdftech.pdf_tech.engine.contract.PageSize
import com.pdftech.pdf_tech.engine.contract.Password
import com.pdftech.pdf_tech.engine.contract.RenderOnlyReason
import com.pdftech.pdf_tech.engine.contract.WorkspaceRef
import kotlinx.parcelize.Parceler
import kotlinx.parcelize.Parcelize

// Ce qui traverse la frontière pour une session (D-062, B ; docs/03-ARCHITECTURE.md §3), comme `Wire.kt` pour une tâche.

/**
 * La demande d'ouverture d'une session : l'entrée, que `:pdf` demande à la source comme pour une tâche, son mot de
 * passe, l'espace de travail que l'appli a créé pour elle (B4), et si l'analyse est voulue ([analysis], B.4 point 2).
 * [id] vient du client : l'ouverture s'annule par `IEngineService.cancel(id)`, comme une tâche.
 */
@Parcelize
internal class SessionRequest(
    val id: Long,
    val input: InputRef,
    val password: Password?,
    val workspace: WorkspaceRef,
    val analysis: Boolean,
) : Parcelable

/**
 * [RenderOnlyReason] sur le fil (`ISessionListener.renderOnly`) : son rang. `:pdf` et l'appli sont le même APK ; un
 * rang inconnu se lit [RenderOnlyReason.INTERNAL], sans lever sur un fil du Binder.
 */
internal val RenderOnlyReason.wire: Int get() = ordinal

internal fun renderOnlyReasonOf(wire: Int): RenderOnlyReason =
    RenderOnlyReason.entries.getOrElse(wire) { RenderOnlyReason.INTERNAL }

/**
 * La réponse d'un rendu sur le fil : le rang de son [result], puis, d'une page rendue, sa taille, le rang de ce qu'elle
 * montre de ses annotations, et son image.
 * Les pixels voyagent hors du tampon de la transaction (`Bitmap.writeToParcel`, comme Read Files Tech).
 *
 * Une image qui ne s'écrit pas (la mémoire partagée manque), ou que l'appli ne sait pas lire, se dit
 * [RenderResult.PageUnrenderable], et la session continue (D-062, C.2). Écrite en réponse, l'image est recyclée aussitôt,
 * même si son écriture a échoué : `:pdf` n'en garde rien. Un tas épuisé pendant l'écriture n'est pas rattrapé : le
 * Binder arrête un processus dont une transaction lève une `Error`.
 */
@Parcelize
internal class RenderReply(val result: RenderResult) : Parcelable {
    companion object : Parceler<RenderReply> {
        private const val RENDERED = 0

        /** Les réponses sans image, dont les rangs sur le fil suivent [RENDERED]. */
        private val bare = listOf(
            RenderResult.PageUnrenderable,
            RenderResult.Ended,
            RenderResult.Busy,
            RenderResult.Exhausted,
            RenderResult.OverlayRefused,
        )

        override fun RenderReply.write(parcel: Parcel, flags: Int) = when (result) {
            is RenderResult.Rendered -> parcel.writeRendered(result, flags)
            else -> parcel.writeBare(result)
        }

        override fun create(parcel: Parcel): RenderReply {
            val wire = parcel.readInt()
            val result = if (wire == RENDERED) parcel.readRendered() else bare.getOrNull(wire - 1)
            return RenderReply(result ?: RenderResult.PageUnrenderable)
        }

        private fun Parcel.writeBare(result: RenderResult) = writeInt(1 + bare.indexOf(result))

        // TooGenericExceptionCaught : `Bitmap` lève une `RuntimeException` nue quand ses pixels ne passent pas.
        @Suppress("TooGenericExceptionCaught")
        private fun Parcel.writeRendered(rendered: RenderResult.Rendered, flags: Int) {
            val start = dataPosition()
            try {
                writeInt(RENDERED)
                writeFloat(rendered.page.width)
                writeFloat(rendered.page.height)
                writeInt(rendered.annotations.ordinal)
                rendered.image.writeToParcel(this, flags)
            } catch (expected: RuntimeException) {
                // Ce qui en est déjà écrit s'enlève : la réponse ne dit que son échec.
                setDataSize(start)
                setDataPosition(start)
                writeBare(RenderResult.PageUnrenderable)
            } finally {
                if (flags and Parcelable.PARCELABLE_WRITE_RETURN_VALUE != 0) rendered.image.recycle()
            }
        }

        // TooGenericExceptionCaught : `Bitmap` lève une `RuntimeException` nue quand ses pixels ne passent pas.
        @Suppress("TooGenericExceptionCaught")
        private fun Parcel.readRendered(): RenderResult = try {
            val page = PageSize(readFloat(), readFloat())
            val annotations = Annotations.entries[readInt()]
            RenderResult.Rendered(Bitmap.CREATOR.createFromParcel(this), page, annotations)
        } catch (expected: RuntimeException) {
            RenderResult.PageUnrenderable
        }
    }
}

/** Ce que `:pdf` répond à un rendu (B7). */
internal sealed interface RenderResult {
    /** L'image de la page, la taille de la page, et ce que l'image montre de ses annotations. */
    class Rendered(val image: Bitmap, val page: PageSize, val annotations: Annotations) : RenderResult

    /** La session ne rend plus rien : fermée, en cours de libération, ou servie par un processus qui va s'arrêter. */
    data object Ended : RenderResult

    /** Un rendu de la session est déjà en vol (B7) : le client les fait l'un après l'autre. */
    data object Busy : RenderResult

    /** PdfRenderer n'a pas su rendre la page, ou son image n'a pas passé la frontière ; la session continue (B6, C.2). */
    data object PageUnrenderable : RenderResult

    /** Le rendu a épuisé le tas de `:pdf`, le premier : le client arrête le processus (C.2). */
    data object Exhausted : RenderResult

    /** Le calque de la page a perdu PdfRenderer en étant refusé (Android 8) : le client arrête le processus (D-062, D.4.3). */
    data object OverlayRefused : RenderResult
}
