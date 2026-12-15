package com.pdftech.pdf_tech.engine.service

import android.content.Context
import com.pdftech.pdf_tech.engine.document.Corpus
import java.io.File

/**
 * Une photographie des dossiers de l'appli que R-17 regarde (docs/03-ARCHITECTURE.md §6 ; D-061, E1) : `filesDir`,
 * `noBackupFilesDir`, `cacheDir` et le stockage externe. Chaque fichier y vaut par sa taille et sa date, chaque
 * dossier par sa présence (sa date change dès qu'on y crée quoi que ce soit, ce que la photographie de ses fichiers
 * voit déjà).
 */
internal class AppFiles private constructor(private val entries: Map<String, String>) {
    /** Ce qui diffère de [before] : créé, supprimé ou changé, chemin par chemin, trié. */
    fun changedSince(before: AppFiles): List<String> =
        (entries.keys + before.entries.keys).filter { entries[it] != before.entries[it] }.sorted()

    companion object {
        private const val DIRECTORY = "dossier"

        /**
         * Les dossiers de [context] hors de ceux du test (le corpus copié, le corpus réel, les exports) et de
         * [workspace], l'espace de travail d'une tâche, que le test juge à part.
         */
        fun beside(context: Context, workspace: File): AppFiles =
            of(context, listOf(Corpus.copies, Corpus.realFolder, ProofExport.root(context), workspace))

        /** Les dossiers de [context], sans [excluded] ni ce qu'ils contiennent. */
        private fun of(context: Context, excluded: Collection<File>): AppFiles {
            val roots = listOfNotNull(
                context.filesDir,
                context.noBackupFilesDir,
                context.cacheDir,
                context.getExternalFilesDir(null),
            )
            val skipped = excluded.map { it.canonicalFile }.toSet()
            val entries = roots.flatMap { root ->
                root.walkTopDown().onEnter { it.canonicalFile !in skipped }.filter { it.canonicalFile !in skipped }
                    .map { it.path to if (it.isDirectory) DIRECTORY else "${it.length()} ${it.lastModified()}" }
                    .toList()
            }
            return AppFiles(entries.toMap())
        }

        /** Le contenu de [directory], chemins relatifs, dossiers compris, trié ; vide s'il n'existe pas. */
        fun inside(directory: File): List<String> =
            directory.walkTopDown().drop(1).map { it.relativeTo(directory).invariantSeparatorsPath }.sorted().toList()
    }
}
