package com.pdftech.pdf_tech.engine.client

import android.os.CancellationSignal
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
 * [cancellation] s'annule quand la tâche cesse, que sa collecte soit annulée ou qu'elle finisse : à passer à
 * `ContentResolver.openFileDescriptor`. Une ouverture qui attend un fournisseur en ligne (un fichier qui se
 * télécharge) cesse alors avec elle ; sans cela, elle tiendrait le fil du Binder, et `:pdf` ne finirait la tâche qu'à
 * son retour, ou serait arrêté au délai de grâce (D-061, E4, T2a).
 *
 * Ne lève pas : ce qui ne s'ouvre pas se dit par [InputOpening.Unavailable], avec son motif. Une exception levée quand
 * même devient `Unavailable(OPEN_FAILED)` à la frontière ([InputSource]) : laissée passer, Binder la journaliserait
 * avec son message, où vit souvent le chemin du fichier (R-25).
 */
public fun interface InputOpener {
    public fun open(input: InputRef, cancellation: CancellationSignal): InputOpening
}

/** Ce que l'appli rend pour une entrée que le moteur demande ; tel quel, il traverse la frontière. */
public sealed interface InputOpening : Parcelable {
    /**
     * [descriptor], ouvert en lecture (« r »). Un fournisseur peut le rendre en lecture et écriture quand même : le
     * moteur ne s'en sert que pour copier l'entrée par `pread` (`job/InputCopy.kt`), puis travaille sur sa copie, et
     * n'y écrit jamais. Il est fermé ici une fois copié dans la réponse : `:pdf` reçoit le sien, et le ferme après
     * usage.
     */
    @Parcelize
    public class Opened(public val descriptor: ParcelFileDescriptor) : InputOpening

    @Parcelize
    public data class Unavailable(val problem: InputProblem) : InputOpening
}

/** L'enveloppe de la réponse de la source d'entrées : la souche AIDL lit son `CREATOR` (voir [JobRequest]). */
@Parcelize
internal class InputReply(val opening: InputOpening) : Parcelable

/**
 * La source d'entrées d'une tâche, côté appli (§3) : le binder que `:pdf` appelle pour chaque entrée.
 *
 * `:pdf` en garde le proxy jusqu'à son prochain ramasse-miettes : la tâche finie ou abandonnée, [close] lâche
 * l'ouvreur, et plus rien ne s'ouvre pour elle ; il annule aussi le signal de ce qui s'ouvre encore.
 */
internal class InputSource(
    private val inputs: List<InputRef>,
    opener: InputOpener,
) : IInputSource.Stub(), AutoCloseable {
    @Volatile
    private var opener: InputOpener? = opener
    private val cancellation = CancellationSignal()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
        callerIsThisApp() && super.onTransact(code, data, reply, flags)

    /**
     * [index] est celui d'une [InputRef] de la demande, pas sa place dans la liste : l'appli n'ouvre que ce que la
     * demande nomme. Le reste est une erreur de programmation, et `IllegalArgumentException` repasse la frontière.
     *
     * La souche écrit la réponse avec `PARCELABLE_WRITE_RETURN_VALUE`, que l'enveloppe passe au descripteur : il se
     * ferme une fois copié, et le processus principal n'en garde aucun.
     */
    override fun open(index: Int): InputReply {
        val input = InputRef(index)
        require(input in inputs) { "entrée $index hors de la demande" }
        val opening = opener?.openOrUnavailable(input) ?: InputOpening.Unavailable(InputProblem.ACCESS_LOST)
        return InputReply(opening)
    }

    override fun close() {
        opener = null
        cancellation.cancel()
    }

    // TooGenericExceptionCaught : un ouvreur qui lève malgré son contrat, l'un des attrape-tout de R-22 ; c'est aussi
    // ce que fait `ContentResolver.openFileDescriptor` quand [cancellation] s'annule (`OperationCanceledException`).
    // Sur ce fil du Binder, l'exception serait journalisée avec son message, où vit souvent le chemin du fichier (R-25).
    @Suppress("TooGenericExceptionCaught")
    private fun InputOpener.openOrUnavailable(input: InputRef): InputOpening = try {
        open(input, cancellation)
    } catch (expected: Exception) {
        InputOpening.Unavailable(InputProblem.OPEN_FAILED)
    }
}
