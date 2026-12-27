package com.pdftech.pdf_tech.data.outputs

import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import com.pdftech.pdf_tech.engine.contract.OutputFile
import java.io.FileNotFoundException
import java.io.IOException

/** Une sortie du moteur, et le nom que l'utilisateur lui verra. */
data class NamedOutput(val output: OutputFile, val name: String)

/** Où publier (D-053). */
sealed interface Destination {
    /** `Documents/PDF Tech/`, ou son dossier [folder] pour plusieurs sorties. */
    data class AppFolder(val folder: String? = null) : Destination

    /** Le document que le sélecteur vient de rendre (« Enregistrer sous… »), pour une seule sortie. */
    data class ChosenDocument(val document: Uri) : Destination

    /** Le dossier que le sélecteur a rendu, pour plusieurs. */
    data class ChosenFolder(val tree: Uri) : Destination
}

/** Une sortie publiée : où elle est, et le nom qu'elle porte vraiment, relu après coup. */
data class PublishedFile(val uri: Uri, val name: String)

/** L'issue d'une publication (docs/03-ARCHITECTURE.md §6), à part de celle du moteur, qui s'arrête à l'espace de travail. */
sealed interface PublishResult {
    data class Published(val files: List<PublishedFile>) : PublishResult

    /** Rien n'est publié ; [left] nomme ce qui n'a pas pu être retiré, au lieu de le taire. */
    data class NotPublished(val problem: PublishProblem, val left: List<String>) : PublishResult
}

/** Pourquoi rien n'est publié : un code, que l'interface traduit (R-23). */
enum class PublishProblem {
    NoRoom,
    AccessLost,
    DestinationMissing,
    NameRefused,

    /** Le document choisi existe déjà et n'est pas vide : l'écrire le tronquerait (D-063, E4 bis). */
    AlreadyThere,
    Other,
}

/** Le document choisi n'est pas vide : rien n'y a été écrit. */
internal class AlreadyThereException : IOException("le document choisi n'est pas vide")

/** Le nom et tous ses numéros sont pris. */
internal class NamesExhaustedException : IOException("aucun nom libre")

private const val MAX_CAUSES = 10

private val PROBLEM_OF_ERRNO = mapOf(
    OsConstants.ENOSPC to PublishProblem.NoRoom,
    OsConstants.EDQUOT to PublishProblem.NoRoom,
    OsConstants.EACCES to PublishProblem.AccessLost,
    OsConstants.EPERM to PublishProblem.AccessLost,
    OsConstants.EROFS to PublishProblem.AccessLost,
    OsConstants.ENOENT to PublishProblem.DestinationMissing,
    OsConstants.ENODEV to PublishProblem.DestinationMissing,
    OsConstants.ENAMETOOLONG to PublishProblem.NameRefused,
)

/** Ce que veut dire [failure] : par son type et son `errno`, jamais par le texte de son message (§7). */
internal fun problemOf(failure: Throwable): PublishProblem {
    val causes = generateSequence(failure) { it.cause }.take(MAX_CAUSES).toList()
    val errno = causes.filterIsInstance<ErrnoException>().firstNotNullOfOrNull { PROBLEM_OF_ERRNO[it.errno] }
    return when {
        errno != null -> errno
        causes.any { it is AlreadyThereException } -> PublishProblem.AlreadyThere
        causes.any { it is NamesExhaustedException } -> PublishProblem.NameRefused
        causes.any { it is SecurityException } -> PublishProblem.AccessLost
        causes.any { it is FileNotFoundException } -> PublishProblem.DestinationMissing
        else -> PublishProblem.Other
    }
}
