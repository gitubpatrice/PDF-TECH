package com.pdftech.pdf_tech.engine.client

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import com.pdftech.pdf_tech.engine.contract.InputProblem
import com.pdftech.pdf_tech.engine.contract.InputRef
import kotlinx.parcelize.Parcelize

/**
 * Ouvre, pour le moteur, les entrées d'une tâche : seule l'appli sait où elles vivent (`data.files`). Appelé sur un fil
 * du Binder, une entrée à la fois, au moment où l'outil la lit.
 *
 * Ne lève jamais : une exception levée là, sur un fil du Binder du processus principal, l'arrêterait. Ce qui ne s'ouvre
 * pas se dit par [InputOpening.Unavailable].
 */
public fun interface InputOpener {
    public fun open(input: InputRef): InputOpening
}

/** Ce que l'appli rend pour une entrée que le moteur demande ; tel quel, il traverse la frontière. */
public sealed interface InputOpening : Parcelable {
    /**
     * [descriptor], ouvert en lecture seule (le moteur le vérifie, et refuse le reste). Il est fermé ici une fois copié
     * dans la réponse : `:pdf` reçoit le sien, et le ferme après usage.
     */
    @Parcelize
    public class Opened(public val descriptor: ParcelFileDescriptor) : InputOpening

    @Parcelize
    public data class Unavailable(val problem: InputProblem) : InputOpening
}

/** L'enveloppe de la réponse de la source d'entrées : la souche AIDL lit son `CREATOR` (voir [JobRequest]). */
@Parcelize
internal class InputReply(val opening: InputOpening) : Parcelable

/** La source d'entrées d'une tâche, côté appli (§3) : le binder que `:pdf` appelle pour chaque entrée. */
internal class InputSource(
    private val inputs: List<InputRef>,
    private val opener: InputOpener,
) : IInputSource.Stub() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    /**
     * La souche écrit la réponse avec `PARCELABLE_WRITE_RETURN_VALUE`, que l'enveloppe passe au descripteur : il se
     * ferme une fois copié, et le processus principal n'en garde aucun.
     */
    override fun open(index: Int): InputReply {
        // Une entrée hors de la demande est une erreur de programmation : IllegalArgumentException repasse la frontière.
        val input = requireNotNull(inputs.getOrNull(index)) { "entrée $index hors de la demande" }
        return InputReply(opener.open(input))
    }
}
