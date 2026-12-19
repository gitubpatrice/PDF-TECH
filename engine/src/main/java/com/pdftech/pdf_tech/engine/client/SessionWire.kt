package com.pdftech.pdf_tech.engine.client

import android.graphics.Bitmap
import android.os.Parcel
import android.os.Parcelable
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

/** L'enveloppe de la réponse d'un rendu : la souche AIDL lit son `CREATOR` (voir [JobRequest]). */
@Parcelize
internal class RenderReply(val result: RenderResult) : Parcelable

/** Ce que `:pdf` répond à un rendu (B7). */
internal sealed interface RenderResult : Parcelable {
    /**
     * L'image de la page, et la taille de la page. Ses pixels voyagent hors du tampon de la transaction
     * (`Bitmap.writeToParcel`, comme Read Files Tech) ; écrite en réponse, elle est recyclée aussitôt, même si son
     * écriture a échoué : `:pdf` n'en garde rien.
     */
    @Parcelize
    class Rendered(val image: Bitmap, val page: PageSize) : RenderResult {
        companion object : Parceler<Rendered> {
            override fun Rendered.write(parcel: Parcel, flags: Int) {
                try {
                    image.writeToParcel(parcel, flags)
                    parcel.writeFloat(page.width)
                    parcel.writeFloat(page.height)
                } finally {
                    if (flags and Parcelable.PARCELABLE_WRITE_RETURN_VALUE != 0) image.recycle()
                }
            }

            override fun create(parcel: Parcel): Rendered =
                Rendered(Bitmap.CREATOR.createFromParcel(parcel), PageSize(parcel.readFloat(), parcel.readFloat()))
        }
    }

    /** La session n'est plus ouverte : fermée, ou en cours de libération. */
    @Parcelize
    data object Ended : RenderResult

    /** Un rendu de la session est déjà en vol (B7) : le client les fait l'un après l'autre. */
    @Parcelize
    data object Busy : RenderResult

    /** PdfRenderer n'a pas su rendre la page ; la session continue (B6). */
    @Parcelize
    data object PageUnrenderable : RenderResult
}
